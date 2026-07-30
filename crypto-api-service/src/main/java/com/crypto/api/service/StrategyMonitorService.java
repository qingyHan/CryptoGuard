package com.crypto.api.service;

import com.crypto.api.entity.StrategyConfig;
import com.crypto.api.entity.SymbolConfig;
import com.crypto.api.dto.MarketDataDTO;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.crypto.common.constants.SystemConstants;
import com.crypto.common.constants.RedisKeys;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;

import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 策略监控服务 - 用户自定义策略的实时监控引擎
 * 
 * 本服务是系统的重要组件，实现了用户在前端配置的预警策略的实时监控。
 * 与Flink的预警引擎不同，本服务从本地融合行情缓存/ClickHouse 快照读取价格，
 * 根据用户自定义的阈值和时间窗口进行检测，确保用户配置的策略能够被准确执行。
 * 
 * 核心功能：
 * 1. 策略读取：每10秒从MySQL数据库读取所有启用的策略配置
 * 2. 价格获取：从本地融合行情缓存获取实时市场价格，缺失时读取 ClickHouse 最新K线
 * 3. 历史缓存：维护价格历史缓存（保留2小时数据），用于计算涨跌幅
 * 4. 策略检测：根据用户配置的阈值和时间窗口检测价格异常
 * 5. 预警生成：满足条件时生成预警记录并保存到数据库
 * 6. 冷却机制：同一策略对同一币种，5分钟内只触发一次，避免重复预警
 * 
 * 支持的策略类型：
 * - PRICE_SPIKE（价格暴涨）：检测指定时间窗口内价格上涨超过阈值
 * - PRICE_DROP（价格暴跌）：检测指定时间窗口内价格下跌超过阈值
 * - VOLUME_ANOMALY（交易量异常）：基于最近1分钟成交量相对基准均值的倍数检测
 * - WHALE_TRADE（巨鲸交易）：基于最近1分钟成交额阈值检测大额成交代理信号
 * 
 * 工作流程：
 * 定时任务（@Scheduled，每10秒） → 读取启用的策略列表（从MySQL） → 
 * 获取当前市场价格（从本地行情链路） → 更新价格历史缓存 → 遍历每个策略：
 * 获取策略适用的币种列表 → 对每个币种：获取历史价格（根据策略的timeWindow参数） → 
 * 计算涨跌幅 = (当前价格 - 历史价格) / 历史价格 * 100 → 判断是否超过阈值 → 
 * 检查冷却期（避免重复预警） → 生成预警记录 → 保存预警到MySQL → 
 * 更新策略的触发次数和最后触发时间
 * 
 * 配置参数说明：
 * - threshold（阈值）：价格变化百分比，例如0.1表示0.1%，5表示5%
 * - timeWindow（时间窗口）：检测的时间范围（单位：分钟），例如1表示1分钟，60表示1小时
 * - symbols（交易对）：策略适用的币种，"*"表示所有支持的币种
 * 
 * 价格历史缓存机制：
 * - 使用ConcurrentHashMap存储每个币种的价格历史（线程安全）
 * - 每个价格点包含：时间戳（毫秒）、价格（BigDecimal）
 * - 自动清理超过2小时的历史数据，节省内存
 * - 支持根据时间窗口查找历史价格（用于计算涨跌幅）
 * 
 * 与Flink预警引擎的区别：
 * 特性对比：
 * - 数据源：Flink预警引擎使用Kafka交易流，策略监控服务使用融合行情/ClickHouse快照
 * - 配置来源：Flink预警引擎使用硬编码阈值，策略监控服务使用用户自定义配置
 * - 检测频率：Flink预警引擎是实时（毫秒级），策略监控服务是定时（10秒）
 * - 适用场景：Flink预警引擎适用于系统级预警（3%等固定规则），策略监控服务适用于用户个性化预警（0.1%等自定义规则）
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@Service
public class StrategyMonitorService {

    private static final String JOB_NAME = "strategy-monitor";
    private final StrategyService strategyService;
    private final AlertService alertService;
    private final ScheduledJobCoordinator scheduledJobCoordinator;
    private final RedisTemplate<String, Object> redisTemplate;
    private final StringRedisTemplate stringRedisTemplate;
    private final MarketDataService marketDataService;
    private final SymbolConfigService symbolConfigService;
    
    // 价格历史缓存（用于计算涨跌幅）—— 使用 ConcurrentLinkedDeque 保证线程安全
    private final Map<String, ConcurrentLinkedDeque<PricePoint>> priceHistory = new ConcurrentHashMap<>();
    
    // [P1-2 FIX] 冷却期持久化到 Redis，重启不丢失
    private static final String COOLDOWN_PREFIX = "strategy:cooldown:";
    private static final int COOLDOWN_MINUTES = 5;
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
            RedisTemplate<String, Object> redisTemplate,
            StringRedisTemplate stringRedisTemplate,
            MarketDataService marketDataService,
            SymbolConfigService symbolConfigService) {
        this.strategyService = strategyService;
        this.alertService = alertService;
        this.scheduledJobCoordinator = scheduledJobCoordinator;
        this.redisTemplate = redisTemplate;
        this.stringRedisTemplate = stringRedisTemplate;
        this.marketDataService = marketDataService;
        this.symbolConfigService = symbolConfigService;
        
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

        if (params == null) {
            return;
        }
        
        // 获取策略适用的币种
        List<String> symbols = getStrategySymbols(strategy);
        
        for (String symbol : symbols) {
            BigDecimal currentPrice = currentPrices.get(symbol);
            if (currentPrice == null) {
                continue;
            }
            
            AlertRecord alert = null;
            
            switch (strategyType) {
                case "PRICE_SPIKE":
                    alert = checkPriceSpike(strategy, symbol, currentPrice, params);
                    break;
                case "PRICE_DROP":
                    alert = checkPriceDrop(strategy, symbol, currentPrice, params);
                    break;
                case "VOLUME_ANOMALY":
                case "VOLUME_ALERT":
                    alert = checkVolumeAnomaly(strategy, symbol, currentPrice, params);
                    break;
                case "WHALE_TRADE":
                case "WHALE_ALERT":
                    alert = checkWhaleTrade(strategy, symbol, currentPrice, params);
                    break;
                default:
                    log.debug("Unknown strategy type: {}", strategyType);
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
                                        BigDecimal currentPrice, Map<String, Object> params) {
        double threshold = getDoubleParam(params, "threshold", 5.0);
        int timeWindow = getIntParam(params, "timeWindow", 60); // 分钟
        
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
        
        // 计算涨幅
        BigDecimal change = currentPrice.subtract(oldPrice)
            .divide(oldPrice, 6, RoundingMode.HALF_UP)
            .multiply(new BigDecimal("100"));
        
        // 检查是否超过阈值（正向涨幅）
        if (change.doubleValue() >= threshold) {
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
                                       BigDecimal currentPrice, Map<String, Object> params) {
        double threshold = getDoubleParam(params, "threshold", 3.0);
        int timeWindow = getIntParam(params, "timeWindow", 30); // 分钟
        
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
        
        // 计算跌幅
        BigDecimal change = currentPrice.subtract(oldPrice)
            .divide(oldPrice, 6, RoundingMode.HALF_UP)
            .multiply(new BigDecimal("100"));
        
        // 检查是否超过阈值（负向跌幅）
        if (change.doubleValue() <= -threshold) {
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
                                           BigDecimal currentPrice, Map<String, Object> params) {
        double multiplier = getDoubleParam(params, "multiplier",
                SystemConstants.AlertThresholds.VOLUME_MULTIPLIER_THRESHOLD.doubleValue());
        int baseWindowHours = Math.max(1, getIntParam(params, "baseWindow", 24));
        int limit = Math.min(1000, Math.max(3, baseWindowHours * 60 + 1));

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
        BigDecimal averageVolume = average(baselineVolumes);
        if (averageVolume == null || averageVolume.compareTo(BigDecimal.ZERO) <= 0) {
            return null;
        }

        BigDecimal ratio = latestVolume.divide(averageVolume, 6, RoundingMode.HALF_UP);
        if (ratio.doubleValue() < multiplier) {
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
                                        BigDecimal currentPrice, Map<String, Object> params) {
        double configuredAmount = getDoubleParam(params, "minAmount",
                SystemConstants.AlertThresholds.WHALE_TRADE_THRESHOLD.doubleValue());
        BigDecimal minAmount = BigDecimal.valueOf(Math.max(1.0d, configuredAmount));

        List<MarketDataDTO.KlineData> klines = fetchRecentMinuteKlines(symbol, 1);
        if (klines.isEmpty()) {
            return null;
        }

        BigDecimal quoteAmount = resolveQuoteVolume(klines.get(0), currentPrice);
        if (quoteAmount == null || quoteAmount.compareTo(minAmount) < 0) {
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
     * [P1-1 FIX] 优先从 Redis 读取 Collector 已缓存的融合价格，失败时降级为本地行情服务。
     */
    Map<String, BigDecimal> fetchCurrentPrices() {
        Map<String, BigDecimal> prices = new HashMap<>();
        List<String> missingSymbols = new ArrayList<>();
        List<String> supportedSymbols = getSupportedSymbolsForMonitoring();
        
        // 优先从 Redis 读取 Collector 写入的融合价格
        for (String symbol : supportedSymbols) {
            BigDecimal cachedPrice = readFusedPriceFromRedis(symbol);
            if (cachedPrice != null) {
                prices.put(symbol, cachedPrice);
            }
        }
        
        // Redis 缺失时只使用本地行情服务，它内部会走 Redis 实时缓存和 ClickHouse 最新K线。
        for (String symbol : supportedSymbols) {
            if (!prices.containsKey(symbol)) {
                try {
                    MarketDataDTO.PriceData priceData = marketDataService.getRealtimePrice(symbol);
                    BigDecimal price = priceData == null ? null : priceData.getPrice();
                    if (price != null && price.compareTo(BigDecimal.ZERO) > 0) {
                        prices.put(symbol, price);
                    } else {
                        missingSymbols.add(symbol);
                    }
                } catch (Exception e) {
                    missingSymbols.add(symbol);
                    log.debug("Local market price lookup failed for {}: {}", symbol, e.getMessage());
                }
            }
        }

        warnMissingPricesIfNeeded(missingSymbols);
        
        return prices;
    }

    private BigDecimal readFusedPriceFromRedis(String symbol) {
        try {
            String cachedPrice = stringRedisTemplate.opsForValue().get(
                    RedisKeys.buildMarketFusedPriceKey(symbol));
            BigDecimal price = toBigDecimal(cachedPrice);
            return price != null && price.compareTo(BigDecimal.ZERO) > 0 ? price : null;
        } catch (Exception e) {
            log.debug("Redis fused price read failed for {}: {}", symbol, e.getMessage());
            return null;
        }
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

    private BigDecimal toBigDecimal(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof Number number) {
            return BigDecimal.valueOf(number.doubleValue());
        }
        if (value instanceof Map<?, ?> map) {
            Object nestedValue = map.get("value");
            if (nestedValue != null) {
                return toBigDecimal(nestedValue);
            }
        }
        String text = value.toString();
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(text.trim());
        } catch (NumberFormatException e) {
            return null;
        }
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
            MarketDataDTO.KlineResponse response = marketDataService.getKlineData(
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

    private BigDecimal average(List<BigDecimal> values) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (BigDecimal value : values) {
            sum = sum.add(value);
        }
        return sum.divide(BigDecimal.valueOf(values.size()), 8, RoundingMode.HALF_UP);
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
     * [P1-2 FIX] 检查冷却期 — 从 Redis 读取，重启后不丢失
     */
    private boolean isInCooldown(String key) {
        try {
            return Boolean.TRUE.equals(redisTemplate.hasKey(COOLDOWN_PREFIX + key));
        } catch (Exception e) {
            log.debug("Redis cooldown check failed for {}: {}", key, e.getMessage());
            return false;
        }
    }

    /**
     * [P1-2 FIX] 设置冷却期 — 写入 Redis 并设置 TTL
     */
    private void setCooldown(String key) {
        try {
            redisTemplate.opsForValue().set(
                    COOLDOWN_PREFIX + key, "1",
                    COOLDOWN_MINUTES, java.util.concurrent.TimeUnit.MINUTES);
        } catch (Exception e) {
            log.warn("Redis cooldown set failed for {}: {}", key, e.getMessage());
        }
    }

    /**
     * 获取double参数
     */
    private double getDoubleParam(Map<String, Object> params, String key, double defaultValue) {
        Object value = params.get(key);
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Number) {
            return ((Number) value).doubleValue();
        }
        try {
            return Double.parseDouble(value.toString());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /**
     * 获取int参数
     */
    private int getIntParam(Map<String, Object> params, String key, int defaultValue) {
        Object value = params.get(key);
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        try {
            return Integer.parseInt(value.toString());
        } catch (NumberFormatException e) {
            return defaultValue;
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
