package com.crypto.api.service;

import com.crypto.api.entity.StrategyConfig;
import com.crypto.api.entity.SymbolConfig;
import com.crypto.api.dto.MarketDataDTO;
import com.crypto.api.port.outbound.MarketDataQueryPort;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.crypto.common.constants.RedisKeys;
import com.crypto.common.utils.DateTimeUtil;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;

import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 按启用的用户策略检查行情并生成告警。
 * 当前价格只使用具有有效资格的融合报价，不以历史参考触发实时策略；
 * 规范 K 线另用于成交量及成交额检测。价格窗口保存在实例内，冷却期保存在 Redis。
 */
@Slf4j
@Service
public final class StrategyMonitorService {

    private static final String JOB_NAME = "strategy-monitor";
    private final StrategyService strategyService;
    private final AlertService alertService;
    private final ScheduledJobCoordinator scheduledJobCoordinator;
    private final StringRedisTemplate stringRedisTemplate;
    private final MarketDataQueryPort marketDataQueryPort;
    private final SymbolConfigService symbolConfigService;
    private final MeterRegistry meterRegistry;
    
    // 价格历史缓存（用于计算涨跌幅）—— 使用 ConcurrentLinkedDeque 保证线程安全
    private final Map<String, ConcurrentLinkedDeque<PricePoint>> priceHistory = new ConcurrentHashMap<>();
    
    // 冷却期持久化到 Redis，重启不丢失
    private static final long MISSING_PRICE_WARN_INTERVAL_MS = Duration.ofMinutes(1).toMillis();
    private volatile long lastMissingPriceWarnAtMs = 0L;
    
    // 统一使用 BTC-USDT 格式，与策略配置和 OKX instrument id 保持一致
    private static final List<String> DEFAULT_SUPPORTED_SYMBOLS = Arrays.asList(
        "BTC-USDT", "ETH-USDT", "BNB-USDT", "SOL-USDT", "XRP-USDT", "ADA-USDT", "DOGE-USDT"
    );
    private static final long SUPPORTED_SYMBOL_CACHE_TTL_MS = Duration.ofMinutes(1).toMillis();
    private volatile List<String> supportedSymbolsCache = DEFAULT_SUPPORTED_SYMBOLS;
    private volatile long supportedSymbolsCacheExpiresAtMs = 0L;

    public StrategyMonitorService(StrategyService strategyService,
            AlertService alertService,
            ScheduledJobCoordinator scheduledJobCoordinator,
            StringRedisTemplate stringRedisTemplate,
            MarketDataQueryPort marketDataQueryPort,
            SymbolConfigService symbolConfigService) {
        this(strategyService, alertService, scheduledJobCoordinator, stringRedisTemplate,
                marketDataQueryPort, symbolConfigService, (MeterRegistry) null);
    }

    @Autowired
    public StrategyMonitorService(StrategyService strategyService,
            AlertService alertService,
            ScheduledJobCoordinator scheduledJobCoordinator,
            StringRedisTemplate stringRedisTemplate,
            MarketDataQueryPort marketDataQueryPort,
            SymbolConfigService symbolConfigService,
            ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this(strategyService, alertService, scheduledJobCoordinator, stringRedisTemplate,
                marketDataQueryPort, symbolConfigService,
                meterRegistryProvider == null ? null : meterRegistryProvider.getIfAvailable());
    }

    StrategyMonitorService(StrategyService strategyService,
            AlertService alertService,
            ScheduledJobCoordinator scheduledJobCoordinator,
            StringRedisTemplate stringRedisTemplate,
            MarketDataQueryPort marketDataQueryPort,
            SymbolConfigService symbolConfigService,
            MeterRegistry meterRegistry) {
        this.strategyService = strategyService;
        this.alertService = alertService;
        this.scheduledJobCoordinator = scheduledJobCoordinator;
        this.stringRedisTemplate = stringRedisTemplate;
        this.marketDataQueryPort = marketDataQueryPort;
        this.symbolConfigService = symbolConfigService;
        this.meterRegistry = meterRegistry;
        
        log.info("StrategyMonitorService initialized - will check strategies every 10 seconds");
    }

    /**
     * 定时检测策略（每10秒执行一次）
     * 
     * 这是服务的核心方法，通过Spring的@Scheduled注解实现定时执行。
     * 执行频率为每10秒一次，这是一个平衡实时性和系统负载的折中方案。
     * 
     * 执行流程：
     * 1. 从数据库查询所有启用的策略配置（enabled=true）
     * 2. 如果没有任何策略，直接返回（节省资源）
     * 3. 批量获取所有支持币种的当前价格（优先本地融合行情，缺失时本地数据兜底）
     * 4. 更新价格历史缓存（用于后续计算涨跌幅）
     * 5. 遍历每个策略，调用checkStrategy进行检测
     * 6. 异常处理：单个策略检测失败不影响其他策略
     * 
     * 性能优化：
     * - 批量获取价格，减少API调用次数
     * - 使用价格历史缓存，避免重复计算
     * - 异常隔离，单个策略失败不影响整体
     */
    @Scheduled(fixedRate = 10000)
    public void monitorStrategies() {
        scheduledJobCoordinator.run(JOB_NAME, this::monitorStrategiesInternal);
    }

    private void monitorStrategiesInternal() {
        try {
            // 1. 获取所有启用的策略
            List<StrategyConfig> enabledStrategies = strategyService.listEnabledStrategiesForMonitoring();
            if (enabledStrategies.isEmpty()) {
                return;
            }
            
            // 2. 获取当前市场数据
            Map<String, BigDecimal> currentPrices = fetchCurrentPrices();
            if (currentPrices.isEmpty()) {
                recordSkipped("no_current_prices");
                log.warn("Failed to fetch current prices");
                return;
            }
            
            // 3. 更新价格历史
            updatePriceHistory(currentPrices);
            
            // 4. 检测每个策略
            for (StrategyConfig strategy : enabledStrategies) {
                try {
                    checkStrategy(strategy, currentPrices);
                } catch (Exception e) {
                    log.error("Error checking strategy {}: {}", strategy.getId(), e.getMessage());
                }
            }
            
        } catch (Exception e) {
            log.error("Strategy monitoring error: {}", e.getMessage());
        }
    }

    /** 已报告过的跳过：策略 id 与当时的类型、参数；参数改动后算新的一次。 */
    private final java.util.Set<String> reportedSkips = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** 这个策略以当前的类型与参数第一次被跳过时为 true。 */
    boolean firstSkipOf(StrategyConfig strategy) {
        return reportedSkips.add(strategy.getId() + ":"
                + java.util.Objects.hash(strategy.getStrategyType(), strategy.getParameters()));
    }

    private void recordSkipped(String reason) {
        if (meterRegistry != null) {
            meterRegistry.counter("strategy.monitor.skipped", "reason", reason).increment();
        }
    }

    /**
     * 检测单个策略
     */
    private void checkStrategy(StrategyConfig strategy, Map<String, BigDecimal> currentPrices) {
        String strategyType = strategy.getStrategyType();
        Map<String, Object> params = strategy.getParameters();
        
        if (strategyType == null || strategyType.isBlank()) {
            log.debug("Skip strategy with blank type: strategyId={}", strategy.getId());
            return;
        }
        strategyType = strategyType.trim().toUpperCase(Locale.ROOT);

        // FR-10：与校验共用参数规则；缺失或越界的旧配置不再换成默认值执行
        Optional<StrategyParameterRules.Values> checked = StrategyParameterRules.values(strategyType, params);
        if (checked.isEmpty()) {
            recordSkipped("invalid_parameters");
            // 审查 R-06：同一策略的同一组参数只报一次（此前每 10 秒一条）；列表里已标出「参数不合规，未执行」
            if (firstSkipOf(strategy)) {
                log.warn("策略参数不合规则或类型不执行，跳过: strategyId={}, type={}, problems={}",
                        strategy.getId(), strategyType, StrategyParameterRules.check(strategyType, params));
            }
            return;
        }
        StrategyParameterRules.Values values = checked.get();
        
        // 获取策略适用的币种
        List<String> symbols = getStrategySymbols(strategy);
        
        for (String symbol : symbols) {
            BigDecimal currentPrice = currentPrices.get(symbol);
            if (currentPrice == null) {
                recordSkipped("missing_symbol_price");
                continue;
            }
            
            AlertRecord alert = null;
            
            switch (strategyType) {
                case "PRICE_SPIKE":
                    alert = checkPriceSpike(strategy, symbol, currentPrice, values);
                    break;
                case "PRICE_DROP":
                    alert = checkPriceDrop(strategy, symbol, currentPrice, values);
                    break;
                case "VOLUME_ANOMALY":
                case "VOLUME_ALERT":
                    alert = checkVolumeAnomaly(strategy, symbol, currentPrice, values);
                    break;
                case "WHALE_TRADE":
                case "WHALE_ALERT":
                    alert = checkWhaleTrade(strategy, symbol, currentPrice, values);
                    break;
                default:
                    throw new IllegalStateException("参数规则放行了引擎不执行的类型: " + strategyType);
            }
            
            if (alert != null) {
                saveAndNotifyAlert(alert, strategy);
            }
        }
    }

    /**
     * 检测价格暴涨策略 - 价格上涨异常检测
     * 
     * 检测指定时间窗口内，价格上涨是否超过用户配置的阈值。
     * 
     * 检测逻辑：
     * 1. 从策略参数中读取阈值（threshold）和时间窗口（timeWindow）
     * 2. 检查冷却期：同一策略对同一币种，5分钟内只触发一次
     * 3. 从价格历史缓存中获取timeWindow分钟前的历史价格
     * 4. 计算涨幅 = (当前价格 - 历史价格) / 历史价格 * 100
     * 5. 判断：如果涨幅 >= 阈值，则触发预警
     * 6. 生成AlertRecord对象，包含预警详细信息
     * 7. 设置冷却期，防止短时间内重复触发
     * 
     * 示例：
     * 策略配置：threshold=0.1, timeWindow=1（1分钟内涨幅超过0.1%）
     * 当前价格：92500，1分钟前价格：92400
     * 涨幅 = (92500-92400)/92400*100 = 0.108% > 0.1%
     * 结果：触发预警
     * 
     * @param strategy 策略配置对象，包含策略ID、名称、参数等
     * @param symbol 交易对符号，如"BTCUSDT"
     * @param currentPrice 当前实时价格
     * @param params 策略参数Map，包含threshold和timeWindow
     * @return 如果触发预警，返回AlertRecord对象；否则返回null
     */
    private AlertRecord checkPriceSpike(StrategyConfig strategy, String symbol, 
                                        BigDecimal currentPrice, StrategyParameterRules.Values params) {
        double threshold = params.decimal("threshold");
        int timeWindow = params.whole("timeWindow"); // 分钟
        
        // 检查冷却期
        String cooldownKey = strategy.getId() + "_" + symbol + "_SPIKE";
        if (isInCooldown(cooldownKey)) {
            return null;
        }
        
        // 获取历史价格
        BigDecimal oldPrice = getHistoricalPrice(symbol, timeWindow);
        if (oldPrice == null || oldPrice.compareTo(BigDecimal.ZERO) <= 0) {
            return null;
        }
        
        // 计算涨幅；判定与策略预览共用（FR-42）
        BigDecimal change = StrategyTriggers.changePercent(currentPrice, oldPrice);
        
        // 检查是否超过阈值（正向涨幅）
        if (StrategyTriggers.priceSpikes(change, threshold)) {
            setCooldown(cooldownKey);
            
            return AlertRecord.builder()
                .alertId(AlertRecord.generateAlertId())
                .alertType(AlertType.PRICE_SPIKE)
                .symbol(symbol)
                .severity(AlertSeverity.fromChangePercent(change.doubleValue()))
                .triggerTime(DateTimeUtil.nowUtc())
                .currentPrice(currentPrice)
                .changePercent(change)
                .message(String.format("[%s] %s价格%d分钟内暴涨%.2f%% (阈值: %.2f%%)", 
                    strategy.getStrategyName(), symbol, timeWindow, change.doubleValue(), threshold))
                .strategyId(strategy.getId())
                .tenantId(strategy.getTenantId())
                .userId(strategy.getUserId())
                .sourceExchange("fused")
                .isRead(false)
                .createdAt(DateTimeUtil.nowUtc())
                .build();
        }
        
        return null;
    }

    /**
     * 检测价格暴跌策略
     */
    private AlertRecord checkPriceDrop(StrategyConfig strategy, String symbol, 
                                       BigDecimal currentPrice, StrategyParameterRules.Values params) {
        double threshold = params.decimal("threshold");
        int timeWindow = params.whole("timeWindow"); // 分钟
        
        // 检查冷却期
        String cooldownKey = strategy.getId() + "_" + symbol + "_DROP";
        if (isInCooldown(cooldownKey)) {
            return null;
        }
        
        // 获取历史价格
        BigDecimal oldPrice = getHistoricalPrice(symbol, timeWindow);
        if (oldPrice == null || oldPrice.compareTo(BigDecimal.ZERO) <= 0) {
            return null;
        }
        
        // 计算跌幅；判定与策略预览共用（FR-42）
        BigDecimal change = StrategyTriggers.changePercent(currentPrice, oldPrice);
        
        // 检查是否超过阈值（负向跌幅）
        if (StrategyTriggers.priceDrops(change, threshold)) {
            setCooldown(cooldownKey);
            
            return AlertRecord.builder()
                .alertId(AlertRecord.generateAlertId())
                .alertType(AlertType.PRICE_DROP)
                .symbol(symbol)
                .severity(AlertSeverity.fromChangePercent(Math.abs(change.doubleValue())))
                .triggerTime(DateTimeUtil.nowUtc())
                .currentPrice(currentPrice)
                .changePercent(change)
                .message(String.format("[%s] %s价格%d分钟内暴跌%.2f%% (阈值: -%.2f%%)", 
                    strategy.getStrategyName(), symbol, timeWindow, Math.abs(change.doubleValue()), threshold))
                .strategyId(strategy.getId())
                .tenantId(strategy.getTenantId())
                .userId(strategy.getUserId())
                .sourceExchange("fused")
                .isRead(false)
                .createdAt(DateTimeUtil.nowUtc())
                .build();
        }
        
        return null;
    }

    /**
     * 检测交易量异常策略。
     *
     * 使用最近 1m K 线的成交量与前序基准窗口均值比较，避免策略配置中的
     * VOLUME_ANOMALY 只存在于前端而后台不执行。
     */
    private AlertRecord checkVolumeAnomaly(StrategyConfig strategy, String symbol,
                                           BigDecimal currentPrice, StrategyParameterRules.Values params) {
        double multiplier = params.decimal("multiplier");
        int baseWindowHours = params.whole("baseWindow");
        int limit = StrategyTriggers.volumeBaselineBars(baseWindowHours) + 1;

        List<MarketDataDTO.KlineData> klines = fetchRecentMinuteKlines(symbol, limit);
        if (klines.size() < 3) {
            return null;
        }

        BigDecimal latestVolume = parsePositiveDecimal(klines.get(0).getVolume());
        if (latestVolume == null) {
            return null;
        }

        List<BigDecimal> baselineVolumes = klines.stream()
                .skip(1)
                .map(kline -> parsePositiveDecimal(kline.getVolume()))
                .filter(Objects::nonNull)
                .toList();
        BigDecimal ratio = StrategyTriggers.volumeRatio(latestVolume, baselineVolumes);
        if (!StrategyTriggers.volumeAnomalous(ratio, multiplier)) {
            return null;
        }

        String cooldownKey = strategy.getId() + "_" + symbol + "_VOLUME";
        if (isInCooldown(cooldownKey)) {
            return null;
        }
        setCooldown(cooldownKey);

        return AlertRecord.builder()
                .alertId(AlertRecord.generateAlertId())
                .alertType(AlertType.VOLUME_ANOMALY)
                .symbol(symbol)
                .severity(AlertSeverity.fromVolumeMultiplier(ratio.doubleValue()))
                .triggerTime(DateTimeUtil.nowUtc())
                .currentPrice(currentPrice)
                .changePercent(ratio)
                .message(String.format("[%s] %s最近1分钟成交量为基准均值的%.2f倍 (阈值: %.2f倍)",
                        strategy.getStrategyName(), symbol, ratio.doubleValue(), multiplier))
                .strategyId(strategy.getId())
                .tenantId(strategy.getTenantId())
                .userId(strategy.getUserId())
                .sourceExchange("kline-1m")
                .isRead(false)
                .createdAt(DateTimeUtil.nowUtc())
                .build();
    }

    /**
     * 检测大额成交代理信号。
     *
     * 当前本服务不直接消费单笔成交流，因此使用最近 1m K 线成交额作为大额成交
     * 代理指标；更细粒度的逐笔巨鲸识别由 Flink/交易流侧继续承担。
     */
    private AlertRecord checkWhaleTrade(StrategyConfig strategy, String symbol,
                                        BigDecimal currentPrice, StrategyParameterRules.Values params) {
        BigDecimal minAmount = BigDecimal.valueOf(params.decimal("minAmount"));

        List<MarketDataDTO.KlineData> klines = fetchRecentMinuteKlines(symbol, 1);
        if (klines.isEmpty()) {
            return null;
        }

        BigDecimal quoteAmount = resolveQuoteVolume(klines.get(0), currentPrice);
        if (!StrategyTriggers.whaleTrade(quoteAmount, minAmount)) {
            return null;
        }

        String cooldownKey = strategy.getId() + "_" + symbol + "_WHALE";
        if (isInCooldown(cooldownKey)) {
            return null;
        }
        setCooldown(cooldownKey);

        return AlertRecord.builder()
                .alertId(AlertRecord.generateAlertId())
                .alertType(AlertType.WHALE_TRADE)
                .symbol(symbol)
                .severity(quoteAmount.compareTo(minAmount.multiply(BigDecimal.TEN)) >= 0
                        ? AlertSeverity.CRITICAL : AlertSeverity.HIGH)
                .triggerTime(DateTimeUtil.nowUtc())
                .currentPrice(currentPrice)
                .changePercent(BigDecimal.ZERO)
                .message(String.format("[%s] %s最近1分钟成交额达到%s USDT (阈值: %s USDT)",
                        strategy.getStrategyName(), symbol,
                        quoteAmount.setScale(2, RoundingMode.HALF_UP).toPlainString(),
                        minAmount.setScale(2, RoundingMode.HALF_UP).toPlainString()))
                .strategyId(strategy.getId())
                .tenantId(strategy.getTenantId())
                .userId(strategy.getUserId())
                .sourceExchange("kline-1m")
                .isRead(false)
                .createdAt(DateTimeUtil.nowUtc())
                .build();
    }

    /**
     * 优先从 Redis 读取 Collector 已缓存的融合价格，失败时降级为本地行情服务。
     */
    Map<String, BigDecimal> fetchCurrentPrices() {
        Map<String, BigDecimal> prices = new HashMap<>();
        List<String> missingSymbols = new ArrayList<>();
        for (String symbol : getSupportedSymbolsForMonitoring()) {
            try {
                MarketDataDTO.PriceData quote = marketDataQueryPort.getCurrentQuote(symbol, "fused");
                if (quote != null && quote.isRealtimeAvailable(java.time.Instant.now())) {
                    prices.put(symbol, quote.getPrice());
                } else {
                    missingSymbols.add(symbol);
                }
            } catch (Exception failure) {
                missingSymbols.add(symbol);
                log.debug("Strategy quote lookup failed: symbol={}, type={}", symbol, failure.getClass().getSimpleName());
            }
        }
        warnMissingPricesIfNeeded(missingSymbols);
        return prices;
    }

    private void warnMissingPricesIfNeeded(List<String> missingSymbols) {
        if (missingSymbols == null || missingSymbols.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastMissingPriceWarnAtMs < MISSING_PRICE_WARN_INTERVAL_MS) {
            return;
        }
        lastMissingPriceWarnAtMs = now;
        log.warn("Strategy monitor skipped symbols without local market price: {}", missingSymbols);
    }

    /**
     * 更新价格历史
     */
    private void updatePriceHistory(Map<String, BigDecimal> currentPrices) {
        long now = System.currentTimeMillis();
        
        for (Map.Entry<String, BigDecimal> entry : currentPrices.entrySet()) {
            String symbol = entry.getKey();
            BigDecimal price = entry.getValue();
            
            ConcurrentLinkedDeque<PricePoint> history = priceHistory.computeIfAbsent(symbol, k -> new ConcurrentLinkedDeque<>());
            history.addLast(new PricePoint(now, price));
            
            // 保留最近2小时的数据
            long cutoff = now - 2L * 60L * 60L * 1000L;
            PricePoint head;
            while ((head = history.peekFirst()) != null && head.timestamp < cutoff) {
                history.pollFirst();
            }
        }
    }

    /**
     * 获取历史价格（指定分钟前）
     */
    private BigDecimal getHistoricalPrice(String symbol, int minutesAgo) {
        ConcurrentLinkedDeque<PricePoint> history = priceHistory.get(symbol);
        if (history == null || history.isEmpty()) {
            return null;
        }
        
        long targetTime = System.currentTimeMillis() - minutesAgo * 60_000L;
        
        // 找到最接近目标时间的价格点
        PricePoint closest = null;
        long minDiff = Long.MAX_VALUE;
        
        for (PricePoint point : history) {
            long diff = Math.abs(point.timestamp - targetTime);
            if (diff < minDiff) {
                minDiff = diff;
                closest = point;
            }
        }
        
        // 如果最接近的点在目标时间之后超过1分钟，则认为数据不足
        if (closest == null || closest.timestamp > targetTime + 60_000L) {
            return null;
        }
        
        return closest.price;
    }

    private List<MarketDataDTO.KlineData> fetchRecentMinuteKlines(String symbol, int limit) {
        try {
            MarketDataDTO.KlineResponse response = marketDataQueryPort.getKlineData(
                    MarketDataDTO.KlineQueryRequest.builder()
                            .symbol(symbol)
                            .interval("1m")
                            .limit(Math.max(1, Math.min(limit, 1000)))
                            .build());
            if (response == null || response.getData() == null) {
                return List.of();
            }
            return response.getData();
        } catch (Exception e) {
            log.debug("Failed to load recent 1m klines for {}: {}", symbol, e.getMessage());
            return List.of();
        }
    }

    private BigDecimal resolveQuoteVolume(MarketDataDTO.KlineData kline, BigDecimal currentPrice) {
        if (kline == null) {
            return null;
        }
        BigDecimal quoteVolume = parsePositiveDecimal(kline.getQuoteVolume());
        if (quoteVolume != null) {
            return quoteVolume;
        }
        BigDecimal volume = parsePositiveDecimal(kline.getVolume());
        if (volume == null || currentPrice == null || currentPrice.compareTo(BigDecimal.ZERO) <= 0) {
            return null;
        }
        return volume.multiply(currentPrice);
    }

    private BigDecimal parsePositiveDecimal(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            BigDecimal parsed = new BigDecimal(value.trim());
            return parsed.compareTo(BigDecimal.ZERO) > 0 ? parsed : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 获取策略适用的币种列表
     */
    List<String> getStrategySymbols(StrategyConfig strategy) {
        String symbols = strategy.getSymbols();
        List<String> supportedSymbols = getSupportedSymbolsForMonitoring();
        
        if (symbols == null || symbols.isEmpty() || "*".equals(symbols.trim())) {
            return List.copyOf(supportedSymbols);
        }
        
        List<String> result = new ArrayList<>();
        for (String s : symbols.split(",")) {
            String trimmed = s.trim().toUpperCase().replace('_', '-');
            if (supportedSymbols.contains(trimmed)) {
                result.add(trimmed);
            }
        }
        
        if (result.isEmpty()) {
            log.warn("Skip strategy {} because configured symbols are unsupported: {}",
                    strategy.getId(), strategy.getSymbols());
            return List.of();
        }

        return result;
    }

    List<String> getSupportedSymbolsForMonitoring() {
        long now = System.currentTimeMillis();
        List<String> cached = supportedSymbolsCache;
        if (cached != null && !cached.isEmpty() && now < supportedSymbolsCacheExpiresAtMs) {
            return cached;
        }

        try {
            List<SymbolConfig> collectableSymbols = symbolConfigService == null
                    ? List.of()
                    : symbolConfigService.getCollectableSymbols();
            List<String> configuredSymbols = collectableSymbols == null
                    ? List.of()
                    : collectableSymbols.stream()
                            .map(SymbolConfig::getSymbol)
                            .map(this::normalizeSymbolToken)
                            .filter(Objects::nonNull)
                            .distinct()
                            .toList();
            if (!configuredSymbols.isEmpty()) {
                supportedSymbolsCache = configuredSymbols;
                supportedSymbolsCacheExpiresAtMs = now + SUPPORTED_SYMBOL_CACHE_TTL_MS;
                return configuredSymbols;
            }
        } catch (Exception e) {
            log.debug("Failed to load collectable symbols for strategy monitor: {}", e.getMessage());
        }

        List<String> fallback = cached != null && !cached.isEmpty() ? cached : DEFAULT_SUPPORTED_SYMBOLS;
        supportedSymbolsCache = fallback;
        supportedSymbolsCacheExpiresAtMs = now + SUPPORTED_SYMBOL_CACHE_TTL_MS;
        return fallback;
    }

    private String normalizeSymbolToken(String rawSymbol) {
        if (rawSymbol == null || rawSymbol.isBlank()) {
            return null;
        }
        String normalized = rawSymbol.trim().toUpperCase().replace('_', '-');
        if (!normalized.contains("-") && normalized.endsWith("USDT") && normalized.length() > 4) {
            normalized = normalized.substring(0, normalized.length() - 4) + "-USDT";
        }
        return normalized.isBlank() ? null : normalized;
    }

    /**
     * 保存并通知预警
     */
    private void saveAndNotifyAlert(AlertRecord alert, StrategyConfig strategy) {
        try {
            // 保存预警
            boolean saved = alertService.saveAlert(alert);
            
            if (saved) {
                log.info("🚨 策略触发预警: [{}] {} - {}", 
                    strategy.getStrategyName(), alert.getSymbol(), alert.getMessage());
                
                // 更新策略触发次数
                strategyService.updateTriggerInfo(strategy.getId());
            }
        } catch (Exception e) {
            log.error("Failed to save alert: {}", e.getMessage());
        }
    }

    /**
     * 检查冷却期 — 从 Redis 读取，重启后不丢失
     */
    private boolean isInCooldown(String key) {
        try {
            return Boolean.TRUE.equals(stringRedisTemplate.hasKey(RedisKeys.buildStrategyCooldownKey(key)));
        } catch (Exception e) {
            log.debug("Redis cooldown check failed for {}: {}", key, e.getMessage());
            return false;
        }
    }

    /**
     * 设置冷却期 — 写入 Redis 并设置 TTL
     */
    private void setCooldown(String key) {
        try {
            stringRedisTemplate.opsForValue().set(
                    RedisKeys.buildStrategyCooldownKey(key), "1",
                    StrategyTriggers.COOLDOWN.toMinutes(), java.util.concurrent.TimeUnit.MINUTES);
        } catch (Exception e) {
            log.warn("Redis cooldown set failed for {}: {}", key, e.getMessage());
        }
    }

    /**
     * 价格点
     */
    private static class PricePoint {
        final long timestamp;
        final BigDecimal price;
        
        PricePoint(long timestamp, BigDecimal price) {
            this.timestamp = timestamp;
            this.price = price;
        }
    }
}
