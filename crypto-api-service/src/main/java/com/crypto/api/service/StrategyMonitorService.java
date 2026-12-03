package com.crypto.api.service;

import com.crypto.api.dto.MarketDataDTO;
import com.crypto.api.entity.StrategyConfig;
import com.crypto.api.entity.SymbolConfig;
import com.crypto.api.port.outbound.MarketDataQueryPort;
import com.crypto.api.port.outbound.MarketDataQueryPort.QuoteStoreUnavailableException;
import com.crypto.api.service.StrategyEvaluationObservations.Key;
import com.crypto.api.service.StrategyEvaluationObservations.Observation;
import com.crypto.api.service.StrategyEvaluationObservations.Reason;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.constants.RedisKeys;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.SymbolUtils;

import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentNavigableMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.TimeUnit;

/**
 * 按启用的用户策略检查行情并生成告警。
 * 当前价格只使用具有有效资格的融合报价，不以历史参考触发实时策略；
 * 规范 K 线另用于成交量及成交额检测。价格窗口保存在实例内，冷却期保存在 Redis。
 */
@Slf4j
@Service
public final class StrategyMonitorService {

    private static final String JOB_NAME = "strategy-monitor";
    static final long SCHEDULE_INTERVAL_MS = 10_000L;
    private final StrategyService strategyService;
    private final AlertService alertService;
    private final ScheduledJobCoordinator scheduledJobCoordinator;
    private final StringRedisTemplate stringRedisTemplate;
    private final MarketDataQueryPort marketDataQueryPort;
    private final SymbolConfigService symbolConfigService;
    private final MeterRegistry meterRegistry;
    private final StrategyEvaluationObservations observations;
    
    private static final long PRICE_SAMPLE_TOLERANCE_MS = Duration.ofMinutes(1).toMillis();
    private static final int DEFAULT_HISTORY_MINUTES = 120;
    private final Map<String, ConcurrentNavigableMap<Long, BigDecimal>> priceHistory = new ConcurrentHashMap<>();
    
    private static final long MISSING_PRICE_WARN_INTERVAL_MS = Duration.ofMinutes(1).toMillis();
    private volatile long lastMissingPriceWarnAtMs = 0L;
    
    private static final long SUPPORTED_SYMBOL_CACHE_TTL_MS = Duration.ofMinutes(1).toMillis();
    private volatile List<String> supportedSymbolsCache = List.of();
    private volatile long supportedSymbolsCacheExpiresAtMs = 0L;

    @Autowired
    public StrategyMonitorService(StrategyService strategyService,
            AlertService alertService,
            ScheduledJobCoordinator scheduledJobCoordinator,
            StringRedisTemplate stringRedisTemplate,
            MarketDataQueryPort marketDataQueryPort,
            SymbolConfigService symbolConfigService,
            StrategyEvaluationObservations observations,
            ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this(strategyService, alertService, scheduledJobCoordinator, stringRedisTemplate,
                marketDataQueryPort, symbolConfigService, observations,
                meterRegistryProvider == null ? null : meterRegistryProvider.getIfAvailable());
    }

    StrategyMonitorService(StrategyService strategyService,
            AlertService alertService,
            ScheduledJobCoordinator scheduledJobCoordinator,
            StringRedisTemplate stringRedisTemplate,
            MarketDataQueryPort marketDataQueryPort,
            SymbolConfigService symbolConfigService,
            StrategyEvaluationObservations observations,
            MeterRegistry meterRegistry) {
        this.strategyService = strategyService;
        this.alertService = alertService;
        this.scheduledJobCoordinator = scheduledJobCoordinator;
        this.stringRedisTemplate = stringRedisTemplate;
        this.marketDataQueryPort = marketDataQueryPort;
        this.symbolConfigService = symbolConfigService;
        this.observations = observations;
        this.meterRegistry = meterRegistry;
        
        log.info("StrategyMonitorService initialized - will check strategies every 10 seconds");
    }

    @Scheduled(fixedRate = SCHEDULE_INTERVAL_MS)
    public void monitorStrategies() {
        scheduledJobCoordinator.run(JOB_NAME, this::monitorStrategiesInternal);
    }

    private void monitorStrategiesInternal() {
        Instant observedAt = observations.now();
        Map<Key, Observation> completed = new HashMap<>();
        try {
            List<StrategyConfig> enabledStrategies = strategyService.listEnabledStrategiesForMonitoring();
            if (enabledStrategies.isEmpty()) {
                priceHistory.clear();
            } else {
                List<String> supportedSymbols = getSupportedSymbolsForMonitoring();
                CurrentPrices currentPrices = fetchCurrentPrices(supportedSymbols);
                if (!supportedSymbols.isEmpty() && currentPrices.prices().isEmpty()) {
                    recordSkipped("no_current_prices");
                }
                long sampledAt = observations.now().toEpochMilli();
                updatePriceHistory(currentPrices.prices(), sampledAt, enabledStrategies, supportedSymbols);
                for (StrategyConfig strategy : enabledStrategies) {
                    Key key = Key.of(strategy);
                    completed.put(key, checkStrategy(strategy, supportedSymbols, currentPrices, observedAt, sampledAt));
                }
            }
            observations.publish(completed);
        } catch (RuntimeException | Error failure) {
            observations.publish(Map.of());
            throw failure;
        }
    }

    /** 已报告过的跳过：策略 id 与当时的类型、参数；参数改动后算新的一次。 */
    private final java.util.Set<String> reportedSkips = ConcurrentHashMap.newKeySet();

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

    private Observation checkStrategy(StrategyConfig strategy, List<String> collectableSymbols,
            CurrentPrices currentPrices, Instant observedAt, long sampledAt) {
        String strategyType = normalizedType(strategy);
        Map<String, Object> params = strategy.getParameters();
        Collection<String> symbols = requestedSymbols(strategy, collectableSymbols);

        // 与校验共用参数规则；缺失或越界的旧配置不再换成默认值执行
        Optional<StrategyParameterRules.Values> checked = StrategyParameterRules.values(strategyType, params);
        if (checked.isEmpty()) {
            if (!strategyType.isBlank()) {
                recordSkipped("invalid_parameters");
                if (firstSkipOf(strategy)) {
                    log.warn("策略参数不合规则或类型不执行，跳过: strategyId={}, type={}, problems={}",
                            strategy.getId(), strategyType, StrategyParameterRules.check(strategyType, params));
                }
            }
            return Observation.of(observedAt, symbols.size(), 0,
                    Map.of(Reason.INVALID_PARAMETERS, Math.max(1, symbols.size())));
        }
        if (symbols.isEmpty()) {
            recordSkipped("target_not_collected");
            return Observation.of(observedAt, 0, 0, Map.of(Reason.TARGET_NOT_COLLECTED, 1));
        }

        Map<Reason, Integer> reasons = new EnumMap<>(Reason.class);
        int evaluated = 0;
        for (String symbol : symbols) {
            TargetDecision decision = evaluateTarget(strategy, strategyType, checked.get(), symbol,
                    currentPrices, sampledAt);
            if (decision.reason() == null) {
                evaluated++;
                if (decision.alert() != null) {
                    saveAndNotifyAlert(decision.alert(), strategy);
                }
            } else {
                reasons.merge(decision.reason(), 1, Integer::sum);
            }
        }
        return Observation.of(observedAt, symbols.size(), evaluated, reasons);
    }

    private TargetDecision evaluateTarget(StrategyConfig strategy, String strategyType,
            StrategyParameterRules.Values values, String symbol, CurrentPrices currentPrices, long sampledAt) {
        BigDecimal currentPrice = currentPrices.prices().get(symbol);
        if (currentPrice == null) {
            Reason reason = currentPrices.unavailable().getOrDefault(symbol, Reason.TARGET_NOT_COLLECTED);
            switch (reason) {
                case TARGET_NOT_COLLECTED -> recordSkipped("target_not_collected");
                // 整轮无可用报价已计一次，避免将同一轮缺价按策略再次累计。
                case MISSING_QUOTE -> {
                    if (!currentPrices.prices().isEmpty()) {
                        recordSkipped("missing_symbol_price");
                    }
                }
                case QUOTE_STORE_UNAVAILABLE -> {
                    if (!currentPrices.prices().isEmpty()) {
                        recordSkipped("quote_store_unavailable");
                    }
                }
                case EVALUATION_FAILED -> recordSkipped("evaluation_failed");
                default -> throw new IllegalStateException("Unexpected quote outcome: " + reason);
            }
            return TargetDecision.skipped(reason);
        }
        try {
            return switch (strategyType) {
                case "PRICE_SPIKE" -> checkPriceSpike(strategy, symbol, currentPrice, values, sampledAt);
                case "PRICE_DROP" -> checkPriceDrop(strategy, symbol, currentPrice, values, sampledAt);
                case "VOLUME_ANOMALY", "VOLUME_ALERT" -> checkVolumeAnomaly(strategy, symbol, currentPrice, values);
                case "WHALE_TRADE", "WHALE_ALERT" -> checkWhaleTrade(strategy, symbol, currentPrice, values);
                default -> throw new IllegalStateException("参数规则放行了引擎不执行的类型: " + strategyType);
            };
        } catch (KlineQueryException failure) {
            recordSkipped("kline_query_failed");
            log.debug("Strategy 1m kline lookup failed: symbol={}, type={}",
                    symbol, failure.getCause().getClass().getSimpleName());
            return TargetDecision.skipped(Reason.KLINE_QUERY_FAILED);
        } catch (RuntimeException failure) {
            recordSkipped("evaluation_failed");
            log.error("Error checking strategy: strategyId={}, symbol={}, type={}",
                    strategy.getId(), symbol, failure.getClass().getSimpleName());
            return TargetDecision.skipped(Reason.EVALUATION_FAILED);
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
     */
    private TargetDecision checkPriceSpike(StrategyConfig strategy, String symbol,
            BigDecimal currentPrice, StrategyParameterRules.Values params, long sampledAt) {
        double threshold = params.decimal("threshold");
        int timeWindow = params.whole("timeWindow"); // 分钟
        
        // 检查冷却期
        String cooldownKey = strategy.getId() + "_" + symbol + "_SPIKE";
        if (isInCooldown(cooldownKey)) {
            return TargetDecision.skipped(Reason.COOLDOWN);
        }
        
        // 获取历史价格
        BigDecimal oldPrice = getHistoricalPrice(symbol, timeWindow, sampledAt);
        if (oldPrice == null || oldPrice.compareTo(BigDecimal.ZERO) <= 0) {
            return TargetDecision.skipped(Reason.PRICE_HISTORY_WARMUP);
        }
        
        // 计算涨幅；判定与策略预览共用
        BigDecimal change = StrategyTriggers.changePercent(currentPrice, oldPrice);
        
        // 检查是否超过阈值（正向涨幅）
        if (StrategyTriggers.priceSpikes(change, threshold)) {
            setCooldown(cooldownKey);
            
            return TargetDecision.evaluated(AlertRecord.builder()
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
                .build());
        }
        
        return TargetDecision.evaluated(null);
    }

    /**
     * 检测价格暴跌策略
     */
    private TargetDecision checkPriceDrop(StrategyConfig strategy, String symbol,
            BigDecimal currentPrice, StrategyParameterRules.Values params, long sampledAt) {
        double threshold = params.decimal("threshold");
        int timeWindow = params.whole("timeWindow"); // 分钟
        
        // 检查冷却期
        String cooldownKey = strategy.getId() + "_" + symbol + "_DROP";
        if (isInCooldown(cooldownKey)) {
            return TargetDecision.skipped(Reason.COOLDOWN);
        }
        
        // 获取历史价格
        BigDecimal oldPrice = getHistoricalPrice(symbol, timeWindow, sampledAt);
        if (oldPrice == null || oldPrice.compareTo(BigDecimal.ZERO) <= 0) {
            return TargetDecision.skipped(Reason.PRICE_HISTORY_WARMUP);
        }
        
        // 计算跌幅；判定与策略预览共用
        BigDecimal change = StrategyTriggers.changePercent(currentPrice, oldPrice);
        
        // 检查是否超过阈值（负向跌幅）
        if (StrategyTriggers.priceDrops(change, threshold)) {
            setCooldown(cooldownKey);
            
            return TargetDecision.evaluated(AlertRecord.builder()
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
                .build());
        }
        
        return TargetDecision.evaluated(null);
    }

    /**
     * 检测交易量异常策略。
     *
     * 使用最近 1m K 线的成交量与前序基准窗口均值比较，避免策略配置中的
     * VOLUME_ANOMALY 只存在于前端而后台不执行。
     */
    private TargetDecision checkVolumeAnomaly(StrategyConfig strategy, String symbol,
                                           BigDecimal currentPrice, StrategyParameterRules.Values params) {
        double multiplier = params.decimal("multiplier");
        int baseWindowHours = params.whole("baseWindow");
        int limit = StrategyTriggers.volumeBaselineBars(baseWindowHours) + 1;

        List<MarketDataDTO.KlineData> klines = fetchRecentMinuteKlines(symbol, limit);
        if (klines.size() < 3) {
            return TargetDecision.skipped(Reason.KLINE_INSUFFICIENT);
        }

        BigDecimal latestVolume = parseNonNegativeDecimal(klines.getFirst().getVolume());
        if (latestVolume == null) {
            return TargetDecision.skipped(Reason.KLINE_INSUFFICIENT);
        }

        List<BigDecimal> baselineVolumes = klines.stream()
                .skip(1)
                .map(kline -> parseNonNegativeDecimal(kline.getVolume()))
                .filter(Objects::nonNull)
                .filter(volume -> volume.signum() > 0)
                .toList();
        BigDecimal ratio = StrategyTriggers.volumeRatio(latestVolume, baselineVolumes);
        if (ratio == null) {
            return TargetDecision.skipped(Reason.KLINE_INSUFFICIENT);
        }
        if (!StrategyTriggers.volumeAnomalous(ratio, multiplier)) {
            return TargetDecision.evaluated(null);
        }

        String cooldownKey = strategy.getId() + "_" + symbol + "_VOLUME";
        if (isInCooldown(cooldownKey)) {
            return TargetDecision.skipped(Reason.COOLDOWN);
        }
        setCooldown(cooldownKey);

        return TargetDecision.evaluated(AlertRecord.builder()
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
                .build());
    }

    /**
     * 检测大额成交代理信号。
     *
     * 当前本服务不直接消费单笔成交流，因此使用最近 1m K 线成交额作为大额成交
     * 代理指标；更细粒度的逐笔巨鲸识别由 Flink/交易流侧继续承担。
     */
    private TargetDecision checkWhaleTrade(StrategyConfig strategy, String symbol,
                                        BigDecimal currentPrice, StrategyParameterRules.Values params) {
        BigDecimal minAmount = BigDecimal.valueOf(params.decimal("minAmount"));

        List<MarketDataDTO.KlineData> klines = fetchRecentMinuteKlines(symbol, 1);
        if (klines.isEmpty()) {
            return TargetDecision.skipped(Reason.KLINE_INSUFFICIENT);
        }

        BigDecimal quoteAmount = resolveQuoteVolume(klines.getFirst(), currentPrice);
        if (quoteAmount == null) {
            return TargetDecision.skipped(Reason.KLINE_INSUFFICIENT);
        }
        if (!StrategyTriggers.whaleTrade(quoteAmount, minAmount)) {
            return TargetDecision.evaluated(null);
        }

        String cooldownKey = strategy.getId() + "_" + symbol + "_WHALE";
        if (isInCooldown(cooldownKey)) {
            return TargetDecision.skipped(Reason.COOLDOWN);
        }
        setCooldown(cooldownKey);

        return TargetDecision.evaluated(AlertRecord.builder()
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
                .build());
    }

    CurrentPrices fetchCurrentPrices(List<String> collectableSymbols) {
        Map<String, BigDecimal> prices = new HashMap<>();
        Map<String, Reason> unavailable = new LinkedHashMap<>();
        for (String symbol : collectableSymbols) {
            try {
                MarketDataDTO.PriceData quote = marketDataQueryPort.getCurrentQuote(symbol, "fused");
                if (quote != null && quote.getQuoteOrigin() == MarketDataDTO.QuoteOrigin.FUSED_SNAPSHOT
                        && quote.isRealtimeAvailable(observations.now())) {
                    prices.put(symbol, quote.getPrice());
                } else {
                    unavailable.put(symbol, Reason.MISSING_QUOTE);
                }
            } catch (QuoteStoreUnavailableException failure) {
                unavailable.put(symbol, Reason.QUOTE_STORE_UNAVAILABLE);
            } catch (RuntimeException failure) {
                unavailable.put(symbol, Reason.EVALUATION_FAILED);
                log.error("Strategy quote lookup failed: symbol={}, type={}", symbol, failure.getClass().getSimpleName());
            }
        }
        warnMissingPricesIfNeeded(unavailable);
        return new CurrentPrices(prices, unavailable);
    }

    private void warnMissingPricesIfNeeded(Map<String, Reason> unavailable) {
        if (unavailable.isEmpty()) {
            return;
        }
        long now = observations.now().toEpochMilli();
        if (now - lastMissingPriceWarnAtMs < MISSING_PRICE_WARN_INTERVAL_MS) {
            return;
        }
        lastMissingPriceWarnAtMs = now;
        log.warn("Strategy monitor skipped quotes: {}", unavailable);
    }

    /**
     * 更新价格历史
     */
    private void updatePriceHistory(Map<String, BigDecimal> currentPrices, long sampledAt,
            List<StrategyConfig> strategies, List<String> collectableSymbols) {
        Set<String> collectable = Set.copyOf(collectableSymbols);
        priceHistory.keySet().retainAll(collectable);
        for (var entry : currentPrices.entrySet()) {
            priceHistory.computeIfAbsent(entry.getKey(), symbol -> new ConcurrentSkipListMap<>())
                    .put(sampledAt, entry.getValue());
        }

        Map<String, Integer> extendedWindows = new HashMap<>();
        for (StrategyConfig strategy : strategies) {
            String type = normalizedType(strategy);
            if ("PRICE_SPIKE".equals(type) || "PRICE_DROP".equals(type)) {
                var values = StrategyParameterRules.values(type, strategy.getParameters());
                if (values.isPresent() && values.get().whole("timeWindow") > DEFAULT_HISTORY_MINUTES) {
                    int windowMinutes = values.get().whole("timeWindow");
                    for (String symbol : requestedSymbols(strategy, collectableSymbols)) {
                        if (collectable.contains(symbol)) {
                            extendedWindows.merge(symbol, windowMinutes, Math::max);
                        }
                    }
                }
            }
        }
        // 仅对实际请求长窗的标的扩容，参数合同约束其最大保留范围。
        priceHistory.entrySet().removeIf(entry -> {
            int windowMinutes = extendedWindows.getOrDefault(entry.getKey(), DEFAULT_HISTORY_MINUTES);
            long cutoff = sampledAt - Duration.ofMinutes(windowMinutes).toMillis() - PRICE_SAMPLE_TOLERANCE_MS;
            entry.getValue().headMap(cutoff, false).clear();
            return entry.getValue().isEmpty();
        });
    }

    /**
     * 获取历史价格（指定分钟前）
     */
    private BigDecimal getHistoricalPrice(String symbol, int minutesAgo, long sampledAt) {
        var history = priceHistory.get(symbol);
        if (history == null || history.isEmpty()) {
            return null;
        }
        long targetTime = sampledAt - Duration.ofMinutes(minutesAgo).toMillis();

        // 窗口须有覆盖目标时间的样本，排除当轮价格和预热期间较新的价格。
        var before = history.floorEntry(targetTime);
        if (before == null || targetTime - before.getKey() > PRICE_SAMPLE_TOLERANCE_MS) {
            return null;
        }
        var after = history.higherEntry(targetTime);
        if (after != null && after.getKey() < sampledAt && after.getKey() - targetTime < targetTime - before.getKey()) {
            return after.getValue();
        }
        return before.getValue();
    }

    private List<MarketDataDTO.KlineData> fetchRecentMinuteKlines(String symbol, int limit) {
        try {
            MarketDataDTO.KlineResponse response = marketDataQueryPort.getKlineData(
                    MarketDataDTO.KlineQueryRequest.builder()
                            .symbol(symbol)
                            .interval("1m")
                            .limit(Math.max(1, Math.min(limit, MarketDataDTO.KlineQueryRequest.MAX_LIMIT)))
                            .build());
            return Objects.requireNonNull(response.getData(), "Missing minute kline samples");
        } catch (RuntimeException failure) {
            throw new KlineQueryException(failure);
        }
    }

    private BigDecimal resolveQuoteVolume(MarketDataDTO.KlineData kline, BigDecimal currentPrice) {
        if (kline == null) {
            return null;
        }
        BigDecimal quoteVolume = parseNonNegativeDecimal(kline.getQuoteVolume());
        if (quoteVolume != null && quoteVolume.signum() > 0) {
            return quoteVolume;
        }
        BigDecimal volume = parseNonNegativeDecimal(kline.getVolume());
        return volume == null ? quoteVolume : volume.multiply(currentPrice);
    }

    private BigDecimal parseNonNegativeDecimal(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            BigDecimal parsed = new BigDecimal(value.trim());
            return parsed.signum() >= 0 ? parsed : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static Collection<String> requestedSymbols(StrategyConfig strategy, List<String> collectableSymbols) {
        String symbols = strategy.getSymbols();
        if (symbols == null || symbols.isEmpty() || "*".equals(symbols.trim())) {
            return collectableSymbols;
        }
        
        Set<String> result = new LinkedHashSet<>();
        for (String s : symbols.split(",")) {
            String trimmed = normalizeSymbolToken(s);
            if (trimmed != null) {
                result.add(trimmed);
            }
        }
        
        return result;
    }

    List<String> getSupportedSymbolsForMonitoring() {
        long now = observations.now().toEpochMilli();
        if (now < supportedSymbolsCacheExpiresAtMs) {
            return supportedSymbolsCache;
        }

        List<String> configuredSymbols = symbolConfigService.getCollectableSymbols().stream()
                .map(SymbolConfig::getSymbol)
                .map(StrategyMonitorService::normalizeSymbolToken)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        supportedSymbolsCache = configuredSymbols;
        supportedSymbolsCacheExpiresAtMs = now + SUPPORTED_SYMBOL_CACHE_TTL_MS;
        return configuredSymbols;
    }

    private static String normalizeSymbolToken(String rawSymbol) {
        if (rawSymbol == null || rawSymbol.isBlank()) {
            return null;
        }
        String normalized = SymbolUtils.normalizeSymbol(rawSymbol);
        return normalized.isBlank() ? null : normalized;
    }

    private static String normalizedType(StrategyConfig strategy) {
        String raw = strategy.getStrategyType();
        return raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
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
                    StrategyTriggers.COOLDOWN.toMinutes(), TimeUnit.MINUTES);
        } catch (Exception e) {
            log.warn("Redis cooldown set failed for {}: {}", key, e.getMessage());
        }
    }

    record CurrentPrices(Map<String, BigDecimal> prices, Map<String, Reason> unavailable) {}

    private record TargetDecision(Reason reason, AlertRecord alert) {
        private static TargetDecision skipped(Reason reason) {
            return new TargetDecision(reason, null);
        }

        private static TargetDecision evaluated(AlertRecord alert) {
            return new TargetDecision(null, alert);
        }
    }

    private static final class KlineQueryException extends RuntimeException {
        private KlineQueryException(RuntimeException cause) {
            super(cause);
        }
    }

}
