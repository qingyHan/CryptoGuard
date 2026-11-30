package com.crypto.api.service;

import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.repository.FeatureModelRepository;
import com.crypto.api.security.CurrentUserContext;
import com.crypto.api.service.risk.AccountPositionProvider;
import com.crypto.api.service.risk.RiskConfigService;
import com.crypto.api.service.support.RealtimeRiskDecisionEngine;
import com.crypto.common.analytics.TechnicalIndicators;
import com.crypto.common.utils.SymbolUtils;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.MonitoringUtils;
import com.crypto.common.analytics.TechnicalIndicators.BollingerBandsResult;
import com.crypto.common.analytics.TechnicalIndicators.KDJResult;
import com.crypto.common.analytics.TechnicalIndicators.MACDResult;
import com.crypto.common.entity.KlineData;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.Duration;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 数据分析服务 - 深度挖掘数据价值
 */
@Service
@Slf4j
public class AnalysisService {

    private static final int MAX_ANALYSIS_MINUTES = 10_080;

    // 趋势方向常量，避免中文字面量散落在比较逻辑中
    private static final String TREND_UP = "上涨";
    private static final String TREND_DOWN = "下跌";
    private static final String TREND_SIDEWAYS = "震荡";
    private static final String TREND_UNKNOWN = "未知";
    private static final int TREND_LONG_WINDOW = 20;

    private static final String ANALYSIS_KLINE_INTERVAL = "1m";

    private final ClickHouseRepository clickHouseRepository;
    private final FeatureModelRepository featureModelRepository;
    private final AlertService alertService;
    private final RiskConfigService riskConfigService;
    private final LiveFeaturePolicy liveFeaturePolicy;

    @Autowired
    public AnalysisService(ClickHouseRepository clickHouseRepository,
            FeatureModelRepository featureModelRepository,
            AlertService alertService,
            RiskConfigService riskConfigService,
            LiveFeaturePolicy liveFeaturePolicy) {
        this.clickHouseRepository = clickHouseRepository;
        this.featureModelRepository = featureModelRepository;
        this.alertService = alertService;
        this.riskConfigService = riskConfigService;
        this.liveFeaturePolicy = liveFeaturePolicy;
    }

    /**
     * 获取趋势分析
     */
    public Map<String, Object> getTrendAnalysis(String symbol, int period) {
        String dbSymbol = SymbolUtils.normalizeSymbol(symbol);
        List<KlineData> latestFirst = queryRecentKlinesLatestFirst(dbSymbol, period, 100);

        if (latestFirst.size() < TREND_LONG_WINDOW) {
            Map<String, Object> unavailable = createEmptyTrend(symbol);
            unavailable.put("dataPoints", latestFirst.size());
            if (!latestFirst.isEmpty()) {
                unavailable.put("currentPrice", latestFirst.getFirst().getClose());
            }
            return unavailable;
        }

        // 反转为时间正序，使 SMA 取末尾 = 最新数据
        BigDecimal currentPrice = latestFirst.get(0).getClose(); // DESC 排序，index 0 = 最新
        List<KlineData> klines = toTimeAscending(latestFirst);

        // 计算移动平均线 — 委托给 TechnicalIndicators
        BigDecimal ma5 = TechnicalIndicators.calculateSMA(klines, 5);
        BigDecimal ma10 = TechnicalIndicators.calculateSMA(klines, 10);
        BigDecimal ma20 = TechnicalIndicators.calculateSMA(klines, TREND_LONG_WINDOW);

        // 判断趋势
        String trendDirection;
        double trendStrength = 0;

        if (ma5.compareTo(ma10) > 0 && ma10.compareTo(ma20) > 0) {
            trendDirection = TREND_UP;
            trendStrength = 75.0;
        } else if (ma5.compareTo(ma10) < 0 && ma10.compareTo(ma20) < 0) {
            trendDirection = TREND_DOWN;
            trendStrength = 75.0;
        } else {
            trendDirection = TREND_SIDEWAYS;
            trendStrength = 40.0;
        }

        Map<String, Object> result = new HashMap<>();
        result.put("symbol", symbol);
        result.put("direction", trendDirection);
        result.put("strength", trendStrength);
        result.put("ma5", ma5);
        result.put("ma10", ma10);
        result.put("ma20", ma20);
        result.put("currentPrice", currentPrice);
        result.put("dataPoints", klines.size());

        return result;
    }

    /**
     * 获取技术指标（增强版：包含MACD、布林带、KDJ）
     */
    public Map<String, Object> getTechnicalIndicators(String symbol) {
        String dbSymbol = SymbolUtils.normalizeSymbol(symbol);
        List<KlineData> latestFirst = queryLatestKlines(dbSymbol, 100);

        if (latestFirst.isEmpty()) {
            return createEmptyIndicators(symbol);
        }

        // 反转列表，使数据按时间正序排列（用于技术指标计算）
        List<KlineData> klines = toTimeAscending(latestFirst);

        Map<String, Object> result = new HashMap<>();
        result.put("symbol", symbol);

        // 基础指标 — 委托给 TechnicalIndicators（Single Source of Truth）
        int rsiPeriod = 14;
        result.put("rsi", klines.size() > rsiPeriod ? TechnicalIndicators.calculateRSI(klines, rsiPeriod) : null);
        result.put("ma5", klines.size() >= 5 ? TechnicalIndicators.calculateSMA(klines, 5) : null);
        result.put("ma10", klines.size() >= 10 ? TechnicalIndicators.calculateSMA(klines, 10) : null);
        result.put("ma20", klines.size() >= 20 ? TechnicalIndicators.calculateSMA(klines, 20) : null);
        result.put("momentum", klines.size() > 10 ? calculateMomentum(klines, 10) : null);
        result.put("volatility", calculateVolatility(klines, 20));

        // MACD 指标 — 至少需34条数据才能获得稳定的 EMA26 + 9日DEA
        if (klines.size() >= 34) {
            MACDResult macdResult = TechnicalIndicators.calculateMACD(klines);
            Map<String, Object> macd = new HashMap<>();
            macd.put("dif", macdResult.dif().doubleValue());
            macd.put("dea", macdResult.dea().doubleValue());
            macd.put("macd", macdResult.macd().doubleValue());
            macd.put("signal", macdResult.signal());
            result.put("macd", macd);
        }

        // 布林带指标 — 委托给 TechnicalIndicators
        if (klines.size() >= 20) {
            BigDecimal currentPrice = klines.get(klines.size() - 1).getClose();
            BollingerBandsResult bbResult = TechnicalIndicators.calculateBollingerBands(klines, 20, 2.0, currentPrice);
            Map<String, Object> bollinger = new HashMap<>();
            bollinger.put("upper", bbResult.getUpper().doubleValue());
            bollinger.put("middle", bbResult.getMiddle().doubleValue());
            bollinger.put("lower", bbResult.getLower().doubleValue());
            bollinger.put("bandwidth", bbResult.getBandwidth());
            bollinger.put("position", bbResult.getPosition());
            result.put("bollinger", bollinger);
        }

        // KDJ 指标 — 委托给 TechnicalIndicators
        if (klines.size() >= 9) {
            KDJResult kdjResult = TechnicalIndicators.calculateKDJ(klines, 9);
            Map<String, Object> kdj = new HashMap<>();
            kdj.put("k", kdjResult.k());
            kdj.put("d", kdjResult.d());
            kdj.put("j", kdjResult.j());
            kdj.put("signal", kdjResult.signal());
            result.put("kdj", kdj);
        }

        return result;
    }

    /**
     * 检测异常
     */
    public Map<String, Object> detectAnomalies(String symbol, int window) {
        window = Math.max(1, Math.min(window, MAX_ANALYSIS_MINUTES));
        String dbSymbol = SymbolUtils.normalizeSymbol(symbol);
        List<KlineData> klines = toTimeAscending(queryRecentKlinesLatestFirst(dbSymbol, window, null));

        List<Map<String, Object>> priceAnomalies = new ArrayList<>();
        List<Map<String, Object>> volumeAnomalies = new ArrayList<>();

        if (klines.size() > 2) {
            BigDecimal avgVolume = calculateAvgVolume(klines);
            double stdVolume = calculateVolumeStd(klines, avgVolume);

            // EWMA价格异常
            double lambda = 0.94;
            double ewmaMean = 0.0;
            double ewmaVar = 0.0;
            double threshold = 4.0;

            // CUSUM交易量异常
            double k = stdVolume * 0.5;
            double h = stdVolume * 5.0;
            double pos = 0.0;
            double neg = 0.0;

            for (int i = 1; i < klines.size(); i++) {
                KlineData previous = klines.get(i - 1);
                KlineData current = klines.get(i);
                if (previous.getClose() == null || current.getClose() == null) {
                    continue;
                }

                BigDecimal prevClose = previous.getClose();
                BigDecimal currClose = current.getClose();
                if (prevClose.compareTo(BigDecimal.ZERO) <= 0) {
                    continue;
                }

                double ret = currClose.subtract(prevClose)
                        .divide(prevClose, 8, RoundingMode.HALF_UP)
                        .doubleValue();

                if (i == 1) {
                    ewmaMean = ret;
                } else {
                    ewmaMean = lambda * ewmaMean + (1 - lambda) * ret;
                }
                double diff = ret - ewmaMean;
                ewmaVar = lambda * ewmaVar + (1 - lambda) * diff * diff;
                double ewmaStd = Math.sqrt(ewmaVar);

                if (ewmaStd > 0 && Math.abs(diff) > threshold * ewmaStd) {
                    Map<String, Object> anomaly = new HashMap<>();
                    anomaly.put("timestamp", current.getCloseTime());
                    anomaly.put("type", "EWMA价格异常");
                    anomaly.put("return", BigDecimal.valueOf(ret * 100).setScale(4, RoundingMode.HALF_UP) + "%");
                    anomaly.put("zScore", BigDecimal.valueOf(diff / ewmaStd).setScale(2, RoundingMode.HALF_UP));
                    anomaly.put("price", current.getClose());
                    priceAnomalies.add(anomaly);
                }

                // CUSUM交易量异常
                double volume = current.getVolume() == null ? 0.0 : current.getVolume().doubleValue();
                double meanVolume = avgVolume.doubleValue();
                pos = Math.max(0.0, pos + (volume - meanVolume) - k);
                neg = Math.min(0.0, neg + (volume - meanVolume) + k);
                if (pos > h || neg < -h) {
                    Map<String, Object> anomaly = new HashMap<>();
                    anomaly.put("timestamp", current.getCloseTime());
                    anomaly.put("type", "CUSUM交易量异常");
                    anomaly.put("volume", current.getVolume());
                    anomaly.put("avgVolume", avgVolume);
                    anomaly.put("cusum", BigDecimal.valueOf(Math.max(pos, Math.abs(neg))).setScale(2, RoundingMode.HALF_UP));
                    volumeAnomalies.add(anomaly);
                    pos = 0.0;
                    neg = 0.0;
                }
            }
        }

        Map<String, Object> result = new HashMap<>();
        result.put("symbol", symbol);
        result.put("priceAnomalies", priceAnomalies);
        result.put("volumeAnomalies", volumeAnomalies);
        result.put("totalAnomalies", priceAnomalies.size() + volumeAnomalies.size());
        result.put("method", "EWMA/CUSUM");
        result.put("windowMinutes", window);

        return result;
    }

    /**
     * 获取支撑位和压力位
     */
    public Map<String, Object> getSupportResistanceLevels(String symbol, int hours) {
        String dbSymbol = SymbolUtils.normalizeSymbol(symbol);
        List<KlineData> klines = queryRecentKlinesLatestFirst(dbSymbol, hours * 60, null);

        if (klines.isEmpty()) {
            return createEmptyLevels(symbol);
        }

        // 使用经典 Pivot Points 算法计算支撑/压力位
        // 取当前周期的 High/Low/Close 计算枢轴点
        BigDecimal periodHigh = klines.stream()
                .map(KlineData::getHigh)
                .max(BigDecimal::compareTo)
                .orElse(BigDecimal.ZERO);
        BigDecimal periodLow = klines.stream()
                .map(KlineData::getLow)
                .min(BigDecimal::compareTo)
                .orElse(BigDecimal.ZERO);
        BigDecimal periodClose = klines.get(0).getClose(); // DESC 排序，第一条为最新
        BigDecimal currentPrice = periodClose;

        // Classic Pivot Point: PP = (H + L + C) / 3
        BigDecimal three = BigDecimal.valueOf(3);
        BigDecimal pp = periodHigh.add(periodLow).add(periodClose)
                .divide(three, 8, RoundingMode.HALF_UP);

        // Support Levels: S1 = 2*PP - H, S2 = PP - (H - L)
        BigDecimal support1 = pp.multiply(BigDecimal.valueOf(2)).subtract(periodHigh);
        BigDecimal support2 = pp.subtract(periodHigh.subtract(periodLow));

        // Resistance Levels: R1 = 2*PP - L, R2 = PP + (H - L)
        BigDecimal resistance1 = pp.multiply(BigDecimal.valueOf(2)).subtract(periodLow);
        BigDecimal resistance2 = pp.add(periodHigh.subtract(periodLow));

        Map<String, Object> result = new HashMap<>();
        result.put("symbol", symbol);
        result.put("pivotPoint", pp);
        result.put("support", support1);
        result.put("support2", support2);
        result.put("resistance", resistance1);
        result.put("resistance2", resistance2);
        result.put("currentPrice", currentPrice);
        result.put("distanceToSupport", currentPrice.subtract(support1).divide(currentPrice, 4, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(100)));
        result.put("distanceToResistance", resistance1.subtract(currentPrice)
                .divide(currentPrice, 4, RoundingMode.HALF_UP).multiply(BigDecimal.valueOf(100)));

        return result;
    }

    /**
     * 获取市场情绪
     */
    public Map<String, Object> getMarketSentiment(String symbol) {
        return buildSentiment(symbol, getTrendAnalysis(symbol, 60), getTechnicalIndicators(symbol));
    }

    /**
     * 多时间框架共振分析。
     *
     * <p>基于最新 1m/5m/15m/1h 特征快照，输出主导方向、置信度、
     * 周期冲突和可消费信号。这里不替代模型信号，而是给模型/预警
     * 增加跨周期一致性判断。</p>
     */
    public Map<String, Object> getMultiTimeframeConfluence(String symbol) {
        String dbSymbol = SymbolUtils.normalizeSymbol(symbol);
        List<String> expectedTimeframes = List.of("1m", "5m", "15m", "1h");
        List<Map<String, Object>> rows = featureModelRepository.queryLatestFeatureSnapshots(List.of(dbSymbol));
        LocalDateTime now = liveFeaturePolicy.nowUtc();
        Map<String, FeatureFrame> framesByTimeframe = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            FeatureFrame frame = FeatureFrame.from(row);
            if (frame != null && expectedTimeframes.contains(frame.timeframe())
                    && liveFeaturePolicy.isCurrent(frame.timeframe(), frame.latestTs(), frame.closedAt(), frame.availableAt(), now)) {
                framesByTimeframe.put(frame.timeframe(), frame);
            }
        }

        List<Map<String, Object>> framePayload = new ArrayList<>();
        List<String> missingTimeframes = new ArrayList<>();
        List<String> riskFlags = new ArrayList<>();
        List<String> drivers = new ArrayList<>();

        double bullishWeight = 0.0d;
        double bearishWeight = 0.0d;
        double availableWeight = 0.0d;
        int availableCount = 0;
        LocalDateTime latestTs = null;

        for (String timeframe : expectedTimeframes) {
            FeatureFrame frame = framesByTimeframe.get(timeframe);
            if (frame == null) {
                missingTimeframes.add(timeframe);
                continue;
            }
            availableCount++;
            double weight = timeframeWeight(timeframe);
            double strength = signalStrength(frame);
            availableWeight += weight;
            latestTs = MonitoringUtils.maxDateTime(latestTs, frame.latestTs());

            if ("BULLISH".equals(frame.direction())) {
                bullishWeight += weight * strength / 100.0d;
            } else if ("BEARISH".equals(frame.direction())) {
                bearishWeight += weight * strength / 100.0d;
            }
            if (frame.rsi() >= 70.0d) {
                riskFlags.add(timeframe + ":OVERBOUGHT");
            } else if (frame.rsi() <= 30.0d) {
                riskFlags.add(timeframe + ":OVERSOLD");
            }
            drivers.add(timeframe + ":" + frame.direction() + "@" + roundDouble(strength));
            framePayload.add(frame.toMap(strength));
        }

        boolean hasConflict = bullishWeight > 0.0d && bearishWeight > 0.0d;
        boolean shortTermDivergence = hasShortTermDivergence(framesByTimeframe);
        if (!missingTimeframes.isEmpty()) {
            riskFlags.add("MISSING_TIMEFRAMES=" + String.join(",", missingTimeframes));
        }
        if (shortTermDivergence) {
            riskFlags.add("SHORT_TERM_DIVERGENCE");
        }

        double alignmentScore = availableWeight <= 0.0d
                ? 0.0d
                : (bullishWeight - bearishWeight) / availableWeight;
        double confidence = Math.min(100.0d, Math.abs(alignmentScore) * 100.0d);
        if (availableCount >= 2 && confidence < 45.0d) {
            riskFlags.add("LOW_CONFIDENCE");
        }

        String dominantDirection = dominantDirection(alignmentScore);
        String status = confluenceStatus(availableCount, confidence, hasConflict, shortTermDivergence);
        String signal = resolveConfluenceSignal(status, dominantDirection);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("symbol", dbSymbol);
        result.put("status", status);
        result.put("signal", signal);
        result.put("dominantDirection", availableCount == 0 ? null : dominantDirection);
        result.put("confidence", availableCount == 0 ? null : roundDouble(confidence));
        result.put("alignmentScore", availableCount == 0 ? null : roundDouble(alignmentScore));
        result.put("bullishWeight", roundDouble(bullishWeight));
        result.put("bearishWeight", roundDouble(bearishWeight));
        result.put("availableCount", availableCount);
        result.put("expectedCount", expectedTimeframes.size());
        result.put("expectedTimeframes", expectedTimeframes);
        result.put("missingTimeframes", missingTimeframes);
        result.put("riskFlags", riskFlags.stream().distinct().toList());
        result.put("drivers", drivers);
        result.put("timeframes", framePayload);
        result.put("latestTs", latestTs);
        result.put("generatedAt", now);
        return result;
    }

    /**
     * Build a realtime risk decision from the latest price and multi-timeframe confluence signal.
     */
    public Map<String, Object> getRealtimeRiskDecision(String symbol, BigDecimal accountEquity, Double riskPct) {
        String dbSymbol = SymbolUtils.normalizeSymbol(symbol);
        List<KlineData> latestFirst = queryLatestKlines(dbSymbol, 1);
        BigDecimal currentPrice = latestFirst.isEmpty() ? BigDecimal.ZERO : latestFirst.get(0).getClose();
        RiskConfigService.ResolvedRiskContext riskContext = resolveRiskContext(dbSymbol, accountEquity, riskPct);
        Map<String, Object> confluence = new LinkedHashMap<>(getMultiTimeframeConfluence(dbSymbol));
        enrichConfluenceWithAccountExposure(confluence, riskContext);
        Map<String, Object> decision = RealtimeRiskDecisionEngine.decide(
                dbSymbol,
                currentPrice,
                confluence,
                riskContext.accountEquity(),
                riskContext.riskPct());
        decision.put("riskConfig", riskContext.configPayload());
        decision.put("accountSnapshot", riskContext.accountPayload());
        return decision;
    }

    private RiskConfigService.ResolvedRiskContext resolveRiskContext(
            String symbol,
            BigDecimal accountEquity,
            Double riskPct) {
        if (riskConfigService != null) {
            return riskConfigService.resolve(
                    CurrentUserContext.requireTenantId(),
                    CurrentUserContext.userIdOrNull(),
                    symbol,
                    accountEquity,
                    riskPct);
        }
        AccountPositionProvider.AccountSnapshot unavailable =
                AccountPositionProvider.AccountSnapshot.unavailable("CONFIG_FALLBACK", "risk-config-service-not-wired");
        BigDecimal effectiveEquity = accountEquity == null || accountEquity.compareTo(BigDecimal.ZERO) <= 0
                ? new BigDecimal("10000")
                : accountEquity;
        Double effectiveRiskPct = riskPct == null ? 1.0d : Math.max(0.1d, Math.min(5.0d, riskPct));
        return new RiskConfigService.ResolvedRiskContext(
                effectiveEquity,
                effectiveRiskPct,
                unavailable,
                null,
                "risk-default");
    }

    private void enrichConfluenceWithAccountExposure(
            Map<String, Object> confluence,
            RiskConfigService.ResolvedRiskContext riskContext) {
        if (riskContext == null
                || riskContext.currentExposure() == null
                || riskContext.accountEquity() == null
                || riskContext.accountEquity().compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }
        BigDecimal exposurePct = riskContext.currentExposure()
                .divide(riskContext.accountEquity(), 8, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(100.0d));
        confluence.put("portfolioExposurePct", exposurePct.doubleValue());
    }

    /**
     * 多因子情绪评分引擎
     *
     * <p>基于 5 个已有数据源的加权评分，输出 0-100 分数 + 驱动因子列表。</p>
     */
    private Map<String, Object> buildSentiment(String symbol,
            Map<String, Object> trend, Map<String, Object> indicators) {

        String trendDirection = Objects.toString(trend.get("direction"), TREND_UNKNOWN);
        Map<?, ?> macdMap = indicators.get("macd") instanceof Map<?, ?> map ? map : Map.of();
        if (!(indicators.get("rsi") instanceof Number rsiValue)
                || !(macdMap.get("macd") instanceof Number histogramValue)
                || !(macdMap.get("signal") instanceof String macdSignal)
                || !(indicators.get("volatility") instanceof Number volatilityValue)
                || !(indicators.get("momentum") instanceof Number momentumValue)
                || !Set.of(TREND_UP, TREND_DOWN, TREND_SIDEWAYS).contains(trendDirection)) {
            return unavailableSentiment(symbol);
        }
        double rsi = rsiValue.doubleValue();
        double macdHistogram = histogramValue.doubleValue();
        double volatility = volatilityValue.doubleValue();
        double momentum = momentumValue.doubleValue();
        if (!Double.isFinite(rsi) || !Double.isFinite(macdHistogram)
                || !Double.isFinite(volatility) || !Double.isFinite(momentum)) {
            return unavailableSentiment(symbol);
        }

        // 因子 1：RSI（权重 25%）
        double rsiContribution = 0.25 * rsi;
        // 因子 2：MACD 方向（权重 25%）
        double macdScore = "BUY".equals(macdSignal) ? 80.0 : "SELL".equals(macdSignal) ? 20.0 : 50.0;
        double macdContribution = 0.25 * macdScore;
        // 因子 3：趋势方向（权重 20%）
        double trendScore = TREND_UP.equals(trendDirection) ? 80.0 : TREND_DOWN.equals(trendDirection) ? 20.0 : 50.0;
        double trendContribution = 0.20 * trendScore;
        // 因子 4：波动率（权重 15%，高波动降低信心）
        // calculateVolatility 返回小数收益率（0.01 代表 1%），先转换为百分比点再归一化。
        double volatilityPercent = volatility * 100.0;
        double volNormalized = Math.max(0, Math.min(100, 50.0 - volatilityPercent * 10));
        double volContribution = 0.15 * volNormalized;
        // 因子 5：动量（权重 15%）
        double momentumScore = Math.max(0, Math.min(100, 50.0 + momentum * 5));
        double momentumContribution = 0.15 * momentumScore;

        int score = (int) Math.round(Math.max(0, Math.min(100,
                rsiContribution + macdContribution + trendContribution + volContribution + momentumContribution)));

        String sentiment;
        String signal;
        if (score >= 75) { sentiment = "极度贪婪"; signal = "警惕回调"; }
        else if (score >= 60) { sentiment = "乐观"; signal = "持续观察"; }
        else if (score <= 25) { sentiment = "极度恐慌"; signal = "可能反弹"; }
        else if (score <= 40) { sentiment = "悲观"; signal = "谨慎操作"; }
        else { sentiment = "中性"; signal = "等待突破"; }

        List<Map<String, Object>> drivers = List.of(
            createDriver("RSI", rsi, rsiContribution, rsi > 50 ? "BULLISH" : "BEARISH"),
            createDriver("MACD", macdHistogram, macdContribution, "BUY".equals(macdSignal) ? "BULLISH" : "SELL".equals(macdSignal) ? "BEARISH" : "NEUTRAL"),
            createDriver("趋势", trendScore, trendContribution, TREND_UP.equals(trendDirection) ? "BULLISH" : TREND_DOWN.equals(trendDirection) ? "BEARISH" : "NEUTRAL"),
            createDriver("波动率", volatility, volContribution, volatility < 0.015 ? "BULLISH" : "BEARISH"),
            createDriver("动量", momentum, momentumContribution, momentum > 0 ? "BULLISH" : "BEARISH")
        );

        Map<String, Object> result = new HashMap<>();
        result.put("symbol", symbol);
        result.put("score", score);
        result.put("status", MeasurementStatus.READY.name());
        result.put("sentiment", sentiment);
        result.put("signal", signal);
        result.put("rsi", rsi);
        result.put("trend", trendDirection);
        result.put("drivers", drivers);
        return result;
    }

    private Map<String, Object> unavailableSentiment(String symbol) {
        return Map.of("symbol", symbol, "status", MeasurementStatus.INSUFFICIENT_DATA.name(),
                "sentiment", "未知", "drivers", List.of());
    }

    private Map<String, Object> createDriver(String name, double rawValue, double contribution, String direction) {
        Map<String, Object> driver = new HashMap<>();
        driver.put("name", name);
        driver.put("value", BigDecimal.valueOf(rawValue).setScale(2, RoundingMode.HALF_UP));
        driver.put("contribution", BigDecimal.valueOf(contribution).setScale(2, RoundingMode.HALF_UP));
        driver.put("direction", direction);
        return driver;
    }

    private boolean hasShortTermDivergence(Map<String, FeatureFrame> framesByTimeframe) {
        FeatureFrame shortFrame = framesByTimeframe.get("1m");
        if (shortFrame == null || "NEUTRAL".equals(shortFrame.direction())) {
            return false;
        }
        for (String higherTimeframe : List.of("15m", "1h")) {
            FeatureFrame higherFrame = framesByTimeframe.get(higherTimeframe);
            if (higherFrame != null && !"NEUTRAL".equals(higherFrame.direction())
                    && !shortFrame.direction().equals(higherFrame.direction())) {
                return true;
            }
        }
        return false;
    }

    private String confluenceStatus(int availableCount, double confidence, boolean hasConflict, boolean shortTermDivergence) {
        if (availableCount < 2) {
            return "INSUFFICIENT_DATA";
        }
        if (shortTermDivergence) {
            return "DIVERGENCE";
        }
        if (hasConflict) {
            return "CONFLICT";
        }
        if (confidence >= 70.0d) {
            return "STRONG_CONFLUENCE";
        }
        if (confidence >= 45.0d) {
            return "CONFLUENCE";
        }
        return "MIXED";
    }

    private String dominantDirection(double alignmentScore) {
        if (alignmentScore >= 0.15d) {
            return "BULLISH";
        }
        if (alignmentScore <= -0.15d) {
            return "BEARISH";
        }
        return "NEUTRAL";
    }

    private String resolveConfluenceSignal(String status, String dominantDirection) {
        boolean tradableStatus = "STRONG_CONFLUENCE".equals(status) || "CONFLUENCE".equals(status);
        if (tradableStatus && "BULLISH".equals(dominantDirection)) {
            return "BUY";
        }
        if (tradableStatus && "BEARISH".equals(dominantDirection)) {
            return "SELL";
        }
        return "HOLD";
    }

    private double timeframeWeight(String timeframe) {
        return switch (timeframe) {
            case "5m" -> 1.5d;
            case "15m" -> 2.0d;
            case "1h" -> 3.0d;
            default -> 1.0d;
        };
    }

    private double signalStrength(FeatureFrame frame) {
        double trendBonus = "NEUTRAL".equals(frame.direction()) ? 0.0d : 15.0d;
        double rsiDistance = Math.min(Math.abs(frame.rsi() - 50.0d) * 1.2d, 30.0d);
        double macdDistance = Math.min(Math.abs(frame.macd()) * 10.0d, 25.0d);
        return Math.min(100.0d, 35.0d + trendBonus + rsiDistance + macdDistance);
    }

    private double roundDouble(double value) {
        return BigDecimal.valueOf(value).setScale(4, RoundingMode.HALF_UP).doubleValue();
    }

    /**
     * 综合报告：复用 trend/indicators 结果，避免重复 ClickHouse 查询
     * 修复前：7 次查询（trend 2次、indicators 2次、levels 1次、anomalies 1次、sentiment 内部再 2次）
     * 修复后：5 次查询（trend 1次、indicators 1次、levels 1次、anomalies 1次、sentiment 复用前两者）
     */
    public Map<String, Object> getComprehensiveReport(String symbol) {
        Map<String, Object> report = new HashMap<>();
        Map<String, Object> trend = getTrendAnalysis(symbol, 60);
        Map<String, Object> indicators = getTechnicalIndicators(symbol);

        report.put("symbol", symbol);
        report.put("trend", trend);
        report.put("indicators", indicators);
        report.put("levels", getSupportResistanceLevels(symbol, 24));
        report.put("sentiment", buildSentiment(symbol, trend, indicators)); // 复用已查询数据
        report.put("volatility", getVolatilityAnalysis(symbol, 24));
        report.put("anomalies", detectAnomalies(symbol, 30));
        report.put("generatedAt", new Date());

        return report;
    }

    /**
     * 重构市场概览：每个 symbol 仅查询 2 次（trend + indicators），
     * sentiment 复用已查询数据。修复前每 symbol 4 次查询 → 修复后 2 次。
     */
    public List<Map<String, Object>> getMarketOverview(String symbols) {
        List<String> symbolList;

        if (symbols == null || symbols.isEmpty()) {
            symbolList = Arrays.asList("BTCUSDT", "ETHUSDT", "XRPUSDT", "ADAUSDT");
        } else {
            symbolList = Arrays.asList(symbols.split(","));
        }

        return symbolList.stream()
                .map(symbol -> {
                    Map<String, Object> overview = new HashMap<>();
                    overview.put("symbol", symbol);
                    try {
                        Map<String, Object> trend = getTrendAnalysis(symbol, 60);
                        Map<String, Object> indicators = getTechnicalIndicators(symbol);
                        overview.put("trend", trend.get("direction"));
                        overview.put("rsi", indicators.get("rsi"));
                        // 复用 trend + indicators 构建 sentiment，避免重复查询
                        Map<String, Object> sentiment = buildSentiment(symbol, trend, indicators);
                        overview.put("sentiment", sentiment.get("sentiment"));
                        overview.put("status", sentiment.get("status"));
                        overview.put("available", MeasurementStatus.READY.name().equals(sentiment.get("status")));
                    } catch (Exception e) {
                        log.warn("市场概览读取失败: symbol={} type={}", symbol, e.getClass().getSimpleName());
                        overview.clear();
                        overview.put("symbol", symbol);
                        overview.put("available", false);
                        overview.put("status", MeasurementStatus.UNAVAILABLE.name());
                    }
                    return overview;
                })
                .collect(Collectors.toList());
    }

    /**
     * 波动率分析：使用真实历史数据计算平均波动率，替代伪造的 0.85 乘数
     */
    public Map<String, Object> getVolatilityAnalysis(String symbol, int hours) {
        String dbSymbol = SymbolUtils.normalizeSymbol(symbol);
        List<KlineData> klines = toTimeAscending(queryRecentKlinesLatestFirst(dbSymbol, hours * 60, null));

        Double volatility = calculateVolatility(klines, klines.size());
        String riskLevel = volatility == null ? "未知" : assessRiskLevel(volatility);

        // 查询过去 7 天的 K 线数据计算真实的历史平均波动率
        Double averageVolatility = calculateHistoricalAverageVolatility(dbSymbol, hours);

        Map<String, Object> result = new HashMap<>();
        result.put("symbol", symbol);
        result.put("volatility", volatility);
        result.put("currentVolatility", volatility);
        result.put("averageVolatility", averageVolatility);
        result.put("riskLevel", riskLevel);
        result.put("hours", hours);
        result.put("dataPoints", klines.size());

        return result;
    }

    /**
     * 获取相关性分析（支持批量分析）
     */
    public Map<String, Object> getCorrelationAnalysis(String symbol1, String symbol2, int hours) {
        String dbSymbol1 = SymbolUtils.normalizeSymbol(symbol1);
        String dbSymbol2 = SymbolUtils.normalizeSymbol(symbol2);
        List<PricePoint> prices1 = queryClosePrices(dbSymbol1, hours, 10000);
        List<PricePoint> prices2 = queryClosePrices(dbSymbol2, hours, 10000);

        CorrelationResult correlationResult = calculateCorrelation(prices1, prices2);

        Map<String, Object> result = new HashMap<>();
        result.put("symbol1", symbol1);
        result.put("symbol2", symbol2);
        result.put("correlation", correlationResult.value());
        result.put("sampleCount", correlationResult.sampleCount());
        result.put("status", correlationResult.status());
        result.put("interpretation", interpretCorrelation(correlationResult));

        return result;
    }

    /**
     * 批量获取相关性矩阵
     */
    public Map<String, Object> getCorrelationMatrix(List<String> symbols, int hours) {
        Map<String, Object> result = new HashMap<>();
        List<List<Double>> matrix = new ArrayList<>();
        List<String> symbolNames = new ArrayList<>();

        // 获取所有币种的价格数据
        Map<String, List<PricePoint>> priceDataMap = new HashMap<>();

        for (String symbol : symbols) {
            String dbSymbol = SymbolUtils.normalizeSymbol(symbol);
            List<PricePoint> prices = queryClosePrices(dbSymbol, hours, 10000);
            priceDataMap.put(symbol, prices);
            // 显示名只取 base asset（如 BTC-USDT → BTC；BTCUSDT → BTC）
            // 原代码 symbol.replace("USDT","") 会把 "BTC-USDT" 错截为 "BTC-"。
            String baseAsset = symbol.contains("-") ? symbol.split("-")[0] : symbol.replace("USDT", "");
            symbolNames.add(baseAsset);
        }

        // 计算相关性矩阵
        for (int i = 0; i < symbols.size(); i++) {
            List<Double> row = new ArrayList<>();
            for (int j = 0; j < symbols.size(); j++) {
                if (i == j) {
                    row.add(1.0); // 自己与自己的相关性为1
                } else {
                    List<PricePoint> prices1 = priceDataMap.get(symbols.get(i));
                    List<PricePoint> prices2 = priceDataMap.get(symbols.get(j));
                    CorrelationResult correlation = calculateCorrelation(prices1, prices2);
                    row.add(correlation.value());
                }
            }
            matrix.add(row);
        }

        result.put("matrix", matrix);
        result.put("symbols", symbolNames);
        return result;
    }

    /**
     * 获取模型信号
     */
    public List<Map<String, Object>> getModelSignals(String symbol, String model, int limit) {
        return getModelSignals(symbol, model, null, limit);
    }

    public List<Map<String, Object>> getModelSignals(String symbol, String model, String timeframe, int limit) {
        String dbSymbol = SymbolUtils.normalizeSymbol(symbol);
        return featureModelRepository.queryModelSignals(dbSymbol, model, timeframe, limit);
    }

    /**
     * 获取当前生效模型信号。
     */
    public List<Map<String, Object>> getActiveModelSignals(String symbol, int limit) {
        return getActiveModelSignals(symbol, null, limit);
    }

    public List<Map<String, Object>> getActiveModelSignals(String symbol, String timeframe, int limit) {
        String dbSymbol = SymbolUtils.normalizeSymbol(symbol);
        return featureModelRepository.queryActiveModelSignals(dbSymbol, timeframe, limit);
    }

    /**
     * 获取模型漂移
     */
    public List<Map<String, Object>> getModelDrift(String symbol, String model, int limit) {
        String dbSymbol = SymbolUtils.normalizeSymbol(symbol);
        return featureModelRepository.queryModelDrifts(dbSymbol, model, limit);
    }

    /**
     * 获取模型信号后验评估
     */
    public List<Map<String, Object>> getModelSignalOutcomes(String symbol, String model, Integer horizonMinutes, int limit) {
        String dbSymbol = SymbolUtils.normalizeSymbol(symbol);
        return featureModelRepository.querySignalOutcomeEvaluations(dbSymbol, model, horizonMinutes, limit);
    }

    /**
     * 获取线上生效路径的模型信号后验评估。
     */
    public List<Map<String, Object>> getActiveModelSignalOutcomes(String symbol, Integer horizonMinutes, int limit) {
        String dbSymbol = SymbolUtils.normalizeSymbol(symbol);
        return featureModelRepository.queryActiveSignalOutcomeEvaluations(dbSymbol, horizonMinutes, limit);
    }

    /**
     * 获取模型信号后验聚合评分卡
     */
    public List<Map<String, Object>> getModelOutcomeScorecards(String symbol, String model, Integer recentHours, int limit) {
        String dbSymbol = SymbolUtils.normalizeSymbol(symbol);
        return featureModelRepository.querySignalOutcomeScorecards(dbSymbol, model, recentHours, limit);
    }

    public List<Map<String, Object>> getModelOutcomeScorecards(String symbol, String model, Integer recentHours,
            int limit, List<FeatureModelRepository.SignalVersion> versions) {
        return featureModelRepository.querySignalOutcomeScorecards(
                SymbolUtils.normalizeSymbol(symbol), model, recentHours, limit, versions);
    }

    /**
     * 获取线上生效路径的模型后验聚合评分卡。
     */
    public List<Map<String, Object>> getActiveModelOutcomeScorecards(String symbol, Integer recentHours, int limit) {
        String dbSymbol = SymbolUtils.normalizeSymbol(symbol);
        return featureModelRepository.queryActiveSignalOutcomeScorecards(dbSymbol, recentHours, limit);
    }

    /**
     * 获取套利机会明细
     */
    public List<Map<String, Object>> getArbitrageAlerts(String symbol, String exchange, Double minSpreadPct, int recentHours, int limit) {
        String dbSymbol = (symbol == null || symbol.isBlank()) ? null : SymbolUtils.normalizeSymbol(symbol);
        return clickHouseRepository.queryArbitrageAlerts(dbSymbol, exchange, minSpreadPct, recentHours, limit);
    }

    /**
     * 获取主链实时套利预警，并映射为套利工作台统一结构。
     */
    public List<Map<String, Object>> getMainlineArbitrageAlerts(String symbol, String exchange, Double minSpreadPct, int recentHours, int limit) {
        String dbSymbol = (symbol == null || symbol.isBlank()) ? null : SymbolUtils.normalizeSymbol(symbol);
        return alertService.getArbitrageWorkbenchItems(dbSymbol, exchange, minSpreadPct, recentHours, limit);
    }

    /**
     * 获取 DQ 隔离事件明细
     */
    public List<Map<String, Object>> getDqQuarantineEvents(String symbol, String exchange, String reasonCode, int limit) {
        String dbSymbol = (symbol == null || symbol.isBlank()) ? null : SymbolUtils.normalizeSymbol(symbol);
        return clickHouseRepository.queryDqQuarantineEvents(dbSymbol, exchange, reasonCode, limit);
    }

    /**
     * 计算皮尔逊相关系数
     */
    private CorrelationResult calculateCorrelation(List<PricePoint> prices1, List<PricePoint> prices2) {
        if (prices1 == null || prices2 == null || prices1.isEmpty() || prices2.isEmpty()) {
            return CorrelationResult.insufficient(0);
        }

        Map<LocalDateTime, BigDecimal> series1 = prices1.stream()
                .filter(point -> point.timestamp() != null && point.close() != null)
                .collect(Collectors.toMap(PricePoint::timestamp, PricePoint::close,
                        (left, right) -> right, LinkedHashMap::new));
        Map<LocalDateTime, BigDecimal> series2 = prices2.stream()
                .filter(point -> point.timestamp() != null && point.close() != null)
                .collect(Collectors.toMap(PricePoint::timestamp, PricePoint::close,
                        (left, right) -> right, LinkedHashMap::new));
        List<LocalDateTime> timestamps = series1.keySet().stream()
                .filter(series2::containsKey)
                .sorted()
                .toList();
        if (timestamps.size() < 3) {
            return CorrelationResult.insufficient(Math.max(0, timestamps.size() - 1));
        }

        // 计算时间对齐后的价格变化率
        List<Double> changes1 = new ArrayList<>();
        List<Double> changes2 = new ArrayList<>();

        for (int i = 1; i < timestamps.size(); i++) {
            BigDecimal prev1 = series1.get(timestamps.get(i - 1));
            BigDecimal curr1 = series1.get(timestamps.get(i));
            BigDecimal prev2 = series2.get(timestamps.get(i - 1));
            BigDecimal curr2 = series2.get(timestamps.get(i));

            if (prev1.compareTo(BigDecimal.ZERO) > 0 && prev2.compareTo(BigDecimal.ZERO) > 0) {
                double change1 = curr1.subtract(prev1).divide(prev1, 8, RoundingMode.HALF_UP).doubleValue();
                double change2 = curr2.subtract(prev2).divide(prev2, 8, RoundingMode.HALF_UP).doubleValue();
                changes1.add(change1);
                changes2.add(change2);
            }
        }

        if (changes1.size() < 2) {
            return CorrelationResult.insufficient(changes1.size());
        }

        // 计算平均值
        double mean1 = changes1.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
        double mean2 = changes2.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);

        // 计算协方差和标准差
        double covariance = 0.0;
        double variance1 = 0.0;
        double variance2 = 0.0;

        for (int i = 0; i < changes1.size(); i++) {
            double diff1 = changes1.get(i) - mean1;
            double diff2 = changes2.get(i) - mean2;
            covariance += diff1 * diff2;
            variance1 += diff1 * diff1;
            variance2 += diff2 * diff2;
        }

        int size = changes1.size();
        covariance /= size;
        double stdDev1 = Math.sqrt(variance1 / size);
        double stdDev2 = Math.sqrt(variance2 / size);

        // 计算相关系数
        if (stdDev1 == 0 || stdDev2 == 0) {
            return CorrelationResult.insufficient(changes1.size());
        }

        double correlation = covariance / (stdDev1 * stdDev2);
        // 限制在-1到1之间
        return new CorrelationResult(
                Math.max(-1.0, Math.min(1.0, correlation)), changes1.size(), "OK");
    }

    private String interpretCorrelation(CorrelationResult result) {
        if (!"OK".equals(result.status()) || result.value() == null) {
            return "数据不足";
        }
        double correlation = result.value();
        double strength = Math.abs(correlation);
        if (strength >= 0.7) {
            return correlation >= 0 ? "强正相关" : "强负相关";
        }
        if (strength >= 0.3) {
            return correlation >= 0 ? "中等正相关" : "中等负相关";
        }
        return "弱相关";
    }

    // ========== 辅助计算方法（非指标类——不在TechnicalIndicators中） ==========

    /**
     * 计算动量指标
     * 修复：klines 为时间正序（earliest→latest），current 应取末尾（最新），previous 取 N 期前
     */
    private double calculateMomentum(List<KlineData> klines, int period) {
        if (klines.size() < period + 1) {
            return 0;
        }

        BigDecimal current = klines.get(klines.size() - 1).getClose();
        BigDecimal previous = klines.get(klines.size() - 1 - period).getClose();

        if (previous.compareTo(BigDecimal.ZERO) == 0) {
            return 0;
        }

        return current.subtract(previous)
                .divide(previous, 8, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(100))
                .doubleValue();
    }

    /**
     * 计算波动率（对数收益率标准差）
     * σ = sqrt(1/n × Σ(ln(P_t/P_{t-1}) - μ)^2)
     */
    private Double calculateVolatility(List<KlineData> klines, int period) {
        if (klines.size() < 2 || period < 2) {
            return null;
        }

        int count = Math.min(period, klines.size());
        List<KlineData> subset = klines.subList(klines.size() - count, klines.size());

        // 计算对数收益率序列
        List<Double> logReturns = new ArrayList<>();
        for (int i = 1; i < subset.size(); i++) {
            KlineData previousBar = subset.get(i - 1);
            KlineData currentBar = subset.get(i);
            if (previousBar == null || currentBar == null
                    || previousBar.getOpenTime() == null || currentBar.getOpenTime() == null
                    || !Duration.between(previousBar.getOpenTime(), currentBar.getOpenTime()).equals(Duration.ofMinutes(1))) {
                return null;
            }
            BigDecimal previous = previousBar.getClose();
            BigDecimal current = currentBar.getClose();
            if (previous == null || current == null) {
                return null;
            }
            double prev = previous.doubleValue();
            double curr = current.doubleValue();
            if (!Double.isFinite(prev) || !Double.isFinite(curr) || prev <= 0 || curr <= 0) {
                return null;
            }
            logReturns.add(Math.log(curr) - Math.log(prev));
        }

        if (logReturns.isEmpty()) {
            return null;
        }

        double mean = logReturns.stream().mapToDouble(Double::doubleValue).average().orElseThrow();
        double variance = logReturns.stream()
                .mapToDouble(r -> (r - mean) * (r - mean))
                .sum() / logReturns.size();

        return Math.sqrt(variance);
    }

    private BigDecimal calculateAvgVolume(List<KlineData> klines) {
        if (klines.isEmpty()) {
            return BigDecimal.ZERO;
        }

        BigDecimal sum = BigDecimal.ZERO;
        for (KlineData kline : klines) {
            sum = sum.add(kline.getVolume());
        }

        return sum.divide(BigDecimal.valueOf(klines.size()), 8, RoundingMode.HALF_UP);
    }

    private double calculateVolumeStd(List<KlineData> klines, BigDecimal mean) {
        if (klines == null || klines.isEmpty() || mean == null) {
            return 0.0;
        }
        double meanVal = mean.doubleValue();
        double variance = 0.0;
        int count = 0;
        for (KlineData kline : klines) {
            if (kline == null || kline.getVolume() == null) {
                continue;
            }
            double diff = kline.getVolume().doubleValue() - meanVal;
            variance += diff * diff;
            count++;
        }
        if (count == 0) {
            return 0.0;
        }
        return Math.sqrt(variance / count);
    }

    /**
     * 评估风险等级（基于对数收益率波动率）
     */
    private String assessRiskLevel(double volatility) {
        if (volatility < 0.005)
            return "低风险";      // <0.5%
        if (volatility < 0.015)
            return "中等风险";    // 0.5%-1.5%
        if (volatility < 0.03)
            return "高风险";      // 1.5%-3%
        return "极高风险";        // >3%
    }

    /**
     * 计算真实的历史平均波动率
     * 查询过去 7 天的 K 线，取最近完整观测窗的波动率均值。
     */
    private Double calculateHistoricalAverageVolatility(String dbSymbol, int currentHours) {
        List<KlineData> historyKlines = toTimeAscending(
                clickHouseRepository.queryCanonicalKlineData(
                        dbSymbol,
                        ANALYSIS_KLINE_INTERVAL,
                        DateTimeUtil.nowUtc().minusDays(7),
                        null,
                        null));

        if (historyKlines.size() < 2) {
            return null;
        }

        // 按 currentHours 的窗口大小将历史数据切分成多个窗口，计算每个窗口的波动率
        int windowSize = Math.max(1, currentHours * 60); // 假设 1 分钟粒度
        int totalPoints = historyKlines.size();
        List<Double> windowVolatilities = new ArrayList<>();

        // 较早不足一个观测窗的片段不参与均值，不改用另一长度的窗口兜底。
        for (int end = totalPoints; end >= windowSize; end -= windowSize) {
            List<KlineData> window = historyKlines.subList(end - windowSize, end);
            Double vol = calculateVolatility(window, window.size());
            if (vol == null) {
                return null;
            }
            windowVolatilities.add(vol);
        }

        if (windowVolatilities.isEmpty()) {
            return null;
        }

        return windowVolatilities.stream().mapToDouble(Double::doubleValue).average().orElseThrow();
    }

    private List<KlineData> queryLatestKlines(String dbSymbol, Integer limit) {
        return safeKlines(clickHouseRepository.queryCanonicalKlineData(
                dbSymbol,
                ANALYSIS_KLINE_INTERVAL,
                null,
                null,
                limit));
    }

    private List<KlineData> queryRecentKlinesLatestFirst(String dbSymbol, int minutes, Integer limit) {
        int safeMinutes = Math.max(1, Math.min(minutes, MAX_ANALYSIS_MINUTES));
        return safeKlines(clickHouseRepository.queryCanonicalKlineData(
                dbSymbol,
                ANALYSIS_KLINE_INTERVAL,
                DateTimeUtil.nowUtc().minusMinutes(safeMinutes),
                null,
                limit == null ? 1_000_000 : Math.min(limit, 1_000_000)));
    }

    private List<PricePoint> queryClosePrices(String dbSymbol, int hours, int limit) {
        return toTimeAscending(clickHouseRepository.queryCanonicalKlineData(
                dbSymbol,
                ANALYSIS_KLINE_INTERVAL,
                DateTimeUtil.nowUtc().minusHours(Math.max(1, hours)),
                null,
                limit)).stream()
                .map(kline -> new PricePoint(kline.getOpenTime(), kline.getClose()))
                .toList();
    }

    private record PricePoint(LocalDateTime timestamp, BigDecimal close) { }

    private record CorrelationResult(Double value, int sampleCount, String status) {
        private static CorrelationResult insufficient(int sampleCount) {
            return new CorrelationResult(null, sampleCount, "INSUFFICIENT_DATA");
        }
    }

    private List<KlineData> toTimeAscending(List<KlineData> latestFirst) {
        List<KlineData> klines = safeKlines(latestFirst);
        Collections.reverse(klines);
        return klines;
    }

    private List<KlineData> safeKlines(List<KlineData> klines) {
        return klines == null ? new ArrayList<>() : new ArrayList<>(klines);
    }

    private Map<String, Object> createEmptyTrend(String symbol) {
        Map<String, Object> result = new HashMap<>();
        result.put("symbol", symbol);
        result.put("direction", TREND_UNKNOWN);
        result.put("status", MeasurementStatus.INSUFFICIENT_DATA.name());
        result.put("message", "数据不足");
        return result;
    }

    private Map<String, Object> createEmptyIndicators(String symbol) {
        Map<String, Object> result = new HashMap<>();
        result.put("symbol", symbol);
        result.put("message", "数据不足");
        return result;
    }

    private Map<String, Object> createEmptyLevels(String symbol) {
        Map<String, Object> result = new HashMap<>();
        result.put("symbol", symbol);
        result.put("message", "数据不足");
        return result;
    }

    private enum MeasurementStatus { READY, INSUFFICIENT_DATA, UNAVAILABLE }

    private record FeatureFrame(
            String timeframe,
            double rsi,
            double macd,
            double vol,
            String trend,
            String featureVersion,
            LocalDateTime latestTs,
            LocalDateTime closedAt,
            LocalDateTime availableAt,
            String direction
    ) {
        static FeatureFrame from(Map<String, Object> row) {
            if (row == null) {
                return null;
            }
            String timeframe = stringValue(row.get("timeframe"));
            Double rsi = MonitoringUtils.toNullableDouble(row.get("rsi"));
            Double macd = MonitoringUtils.toNullableDouble(row.get("macd"));
            Double vol = MonitoringUtils.toNullableDouble(row.get("vol"));
            String trend = stringValue(row.get("trend"));
            String featureVersion = stringValue(row.get("feature_version"));
            LocalDateTime latestTs = MonitoringUtils.toLocalDateTime(row.get("latest_ts"));
            if (timeframe.isBlank() || rsi == null || rsi < 0.0d || rsi > 100.0d
                    || macd == null || vol == null || vol < 0.0d || trend.isBlank()) {
                return null;
            }
            return new FeatureFrame(
                    timeframe,
                    rsi,
                    macd,
                    vol,
                    trend,
                    featureVersion,
                    latestTs,
                    MonitoringUtils.toLocalDateTime(row.get("closed_at")),
                    MonitoringUtils.toLocalDateTime(row.get("available_at")),
                    directionOf(trend, rsi, macd));
        }

        Map<String, Object> toMap(double strength) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("timeframe", timeframe);
            payload.put("direction", direction);
            payload.put("strength", BigDecimal.valueOf(strength).setScale(2, RoundingMode.HALF_UP).doubleValue());
            payload.put("rsi", BigDecimal.valueOf(rsi).setScale(2, RoundingMode.HALF_UP).doubleValue());
            payload.put("macd", BigDecimal.valueOf(macd).setScale(6, RoundingMode.HALF_UP).doubleValue());
            payload.put("vol", BigDecimal.valueOf(vol).setScale(4, RoundingMode.HALF_UP).doubleValue());
            payload.put("trend", trend);
            payload.put("featureVersion", featureVersion);
            payload.put("latestTs", latestTs);
            return payload;
        }

        private static String directionOf(String trend, double rsi, double macd) {
            String normalizedTrend = trend == null ? "" : trend.trim().toUpperCase(Locale.ROOT);
            if (normalizedTrend.contains("UP") || normalizedTrend.contains("BULL")
                    || normalizedTrend.contains("上涨")) {
                return "BULLISH";
            }
            if (normalizedTrend.contains("DOWN") || normalizedTrend.contains("BEAR")
                    || normalizedTrend.contains("下跌")) {
                return "BEARISH";
            }
            if (macd > 0.0d && rsi >= 50.0d) {
                return "BULLISH";
            }
            if (macd < 0.0d && rsi <= 50.0d) {
                return "BEARISH";
            }
            if (rsi >= 60.0d) {
                return "BULLISH";
            }
            if (rsi <= 40.0d) {
                return "BEARISH";
            }
            return "NEUTRAL";
        }

        private static String stringValue(Object value) {
            return value == null ? "" : String.valueOf(value).trim();
        }
    }
}
