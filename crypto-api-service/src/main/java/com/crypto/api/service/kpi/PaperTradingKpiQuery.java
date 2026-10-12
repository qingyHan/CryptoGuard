package com.crypto.api.service.kpi;

import com.crypto.cognition.logging.CognitionKpiResponse;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 查询模拟交易累计快照与固定窗口指标。 */
@Slf4j
@Component
public class PaperTradingKpiQuery {

    private static final double PAPER_TRADING_RISK_BREACH_THRESHOLD_PCT = 2.0d;
    private static final String PAPER_TRADING_OUTCOME_MODE_CUMULATIVE_SNAPSHOT = "CUMULATIVE_SNAPSHOT";
    private static final String PAPER_TRADING_RISK_METRIC_SNAPSHOT_MAX_DRAWDOWN = "SNAPSHOT_MAX_DRAWDOWN";
    private static final String PAPER_TRADING_OUTCOME_MODE_FIXED_HORIZON = "FIXED_HORIZON";
    private static final String PAPER_TRADING_RISK_METRIC_MAX_ADVERSE_EXCURSION = "MAX_ADVERSE_EXCURSION";
    private static final String PAPER_TRADING_FIXED_HORIZON_STATUS_READY = "READY";
    private static final String PAPER_TRADING_FIXED_HORIZON_STATUS_NO_SAMPLE = "NO_SAMPLE";
    private static final String PAPER_TRADING_FIXED_HORIZON_STATUS_UNAVAILABLE = "UNAVAILABLE";
    private static final String PAPER_TRADING_FIXED_HORIZON_REASON_READY = "fixed_horizon_samples_available";
    private static final String PAPER_TRADING_FIXED_HORIZON_REASON_NO_SAMPLE = "no_completed_fixed_horizon_outcome";
    private static final String PAPER_TRADING_FIXED_HORIZON_REASON_UNAVAILABLE = "fixed_horizon_read_model_unavailable";
    private static final String PAPER_TRADING_SCOPE_ALL = "ALL";
    private static final Set<String> PAPER_TRADING_FEED_MODES = Set.of("REALTIME", "MANUAL_DEBUG");
    private final JdbcTemplate clickHouseJdbcTemplate;

    @SuppressFBWarnings(
            value = "EI_EXPOSE_REP2",
            justification = "JdbcTemplate 是由 Spring 管理并按设计共享的线程安全查询依赖")
    public PaperTradingKpiQuery(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    public CognitionKpiResponse query(
            String symbol,
            String feedMode,
            String signalSource,
            String strategyType,
            String interval,
            String accountId) {
        return queryPaperTradingKpi(symbol, feedMode, signalSource, strategyType, interval, accountId);
    }

    private CognitionKpiResponse queryPaperTradingKpi(
            String symbol,
            String paperTradingFeedMode,
            String paperTradingSignalSource,
            String paperTradingStrategyType,
            String paperTradingInterval,
            String paperTradingAccountId
    ) {
        PaperTradingKpiScope scope = paperTradingKpiScope(
                symbol,
                paperTradingFeedMode,
                paperTradingSignalSource,
                paperTradingStrategyType,
                paperTradingInterval,
                paperTradingAccountId
        );
        CognitionKpiResponse cumulativeKpi;
        String sql = "SELECT " +
                "    countIf(event_type = 'paper_trading_signal') as paper_trading_signal_count, " +
                "    countIf(event_type = 'paper_trading_signal' " +
                "      AND JSONExtractString(extra_json, 'feedMode') = 'REALTIME') " +
                "      as paper_trading_realtime_count, " +
                "    countIf(event_type = 'paper_trading_signal' " +
                "      AND JSONExtractString(extra_json, 'feedMode') = 'MANUAL_DEBUG') " +
                "      as paper_trading_manual_count, " +
                "    if(countIf(event_type = 'paper_trading_signal') = 0, 0.0, " +
                "      toFloat64(countIf(event_type = 'paper_trading_signal' " +
                "        AND JSONExtractString(extra_json, 'feedMode') = 'REALTIME')) / " +
                "      countIf(event_type = 'paper_trading_signal')) as paper_trading_realtime_rate, " +
                "    countIf(event_type = 'paper_trading_signal' " +
                "      AND JSONExtractString(extra_json, 'decisionTraceId') != '' " +
                "      AND JSONExtractInt(extra_json, 'decisionTriggerTimestamp') > 0) " +
                "      as paper_trading_traceable_count, " +
                "    if(countIf(event_type = 'paper_trading_signal') = 0, 0.0, " +
                "      toFloat64(countIf(event_type = 'paper_trading_signal' " +
                "        AND JSONExtractString(extra_json, 'decisionTraceId') != '' " +
                "        AND JSONExtractInt(extra_json, 'decisionTriggerTimestamp') > 0)) / " +
                "      countIf(event_type = 'paper_trading_signal')) as paper_trading_traceable_rate, " +
                "    countIf(event_type = 'paper_trading_signal' " +
                "      AND JSONHas(extra_json, 'resultTotalReturnPct')) as paper_trading_outcome_count, " +
                "    if(countIf(event_type = 'paper_trading_signal' " +
                "      AND JSONHas(extra_json, 'resultTotalReturnPct')) = 0, 0.0, " +
                "      avgIf(JSONExtractFloat(extra_json, 'resultTotalReturnPct'), " +
                "        event_type = 'paper_trading_signal' AND JSONHas(extra_json, 'resultTotalReturnPct'))) " +
                "      as paper_trading_avg_return_pct, " +
                "    if(countIf(event_type = 'paper_trading_signal' " +
                "      AND JSONHas(extra_json, 'resultMaxDrawdownPct')) = 0, 0.0, " +
                "      avgIf(JSONExtractFloat(extra_json, 'resultMaxDrawdownPct'), " +
                "        event_type = 'paper_trading_signal' AND JSONHas(extra_json, 'resultMaxDrawdownPct'))) " +
                "      as paper_trading_avg_max_drawdown_pct, " +
                "    if(countIf(event_type = 'paper_trading_signal' " +
                "      AND JSONHas(extra_json, 'resultWinRatePct')) = 0, 0.0, " +
                "      avgIf(JSONExtractFloat(extra_json, 'resultWinRatePct'), " +
                "        event_type = 'paper_trading_signal' AND JSONHas(extra_json, 'resultWinRatePct'))) " +
                "      as paper_trading_avg_win_rate_pct, " +
                "    countIf(event_type = 'paper_trading_signal' " +
                "      AND JSONHas(extra_json, 'resultTotalReturnPct') " +
                "      AND (JSONExtractString(extra_json, 'signal') = 'BUY' " +
                "        OR JSONExtractString(extra_json, 'signal') = 'SELL')) " +
                "      as paper_trading_direction_evaluated_count, " +
                "    countIf(event_type = 'paper_trading_signal' " +
                "      AND JSONHas(extra_json, 'resultTotalReturnPct') " +
                "      AND ((JSONExtractString(extra_json, 'signal') = 'BUY' " +
                "        AND JSONExtractFloat(extra_json, 'resultTotalReturnPct') > 0) " +
                "        OR (JSONExtractString(extra_json, 'signal') = 'SELL' " +
                "        AND JSONExtractFloat(extra_json, 'resultTotalReturnPct') < 0))) " +
                "      as paper_trading_direction_hit_count, " +
                "    if(countIf(event_type = 'paper_trading_signal' " +
                "      AND JSONHas(extra_json, 'resultTotalReturnPct') " +
                "      AND (JSONExtractString(extra_json, 'signal') = 'BUY' " +
                "        OR JSONExtractString(extra_json, 'signal') = 'SELL')) = 0, 0.0, " +
                "      toFloat64(countIf(event_type = 'paper_trading_signal' " +
                "        AND JSONHas(extra_json, 'resultTotalReturnPct') " +
                "        AND ((JSONExtractString(extra_json, 'signal') = 'BUY' " +
                "          AND JSONExtractFloat(extra_json, 'resultTotalReturnPct') > 0) " +
                "          OR (JSONExtractString(extra_json, 'signal') = 'SELL' " +
                "          AND JSONExtractFloat(extra_json, 'resultTotalReturnPct') < 0)))) / " +
                "      countIf(event_type = 'paper_trading_signal' " +
                "        AND JSONHas(extra_json, 'resultTotalReturnPct') " +
                "        AND (JSONExtractString(extra_json, 'signal') = 'BUY' " +
                "          OR JSONExtractString(extra_json, 'signal') = 'SELL'))) " +
                "      as paper_trading_direction_hit_rate, " +
                "    countIf(event_type = 'paper_trading_signal' " +
                "      AND JSONHas(extra_json, 'resultMaxDrawdownPct')) " +
                "      as paper_trading_risk_evaluated_count, " +
                "    countIf(event_type = 'paper_trading_signal' " +
                "      AND JSONHas(extra_json, 'resultMaxDrawdownPct') " +
                "      AND abs(JSONExtractFloat(extra_json, 'resultMaxDrawdownPct')) >= " +
                PAPER_TRADING_RISK_BREACH_THRESHOLD_PCT + ") " +
                "      as paper_trading_risk_breach_count, " +
                "    if(countIf(event_type = 'paper_trading_signal' " +
                "      AND JSONHas(extra_json, 'resultMaxDrawdownPct')) = 0, 0.0, " +
                "      toFloat64(countIf(event_type = 'paper_trading_signal' " +
                "        AND JSONHas(extra_json, 'resultMaxDrawdownPct') " +
                "        AND abs(JSONExtractFloat(extra_json, 'resultMaxDrawdownPct')) >= " +
                PAPER_TRADING_RISK_BREACH_THRESHOLD_PCT + ")) / " +
                "      countIf(event_type = 'paper_trading_signal' " +
                "        AND JSONHas(extra_json, 'resultMaxDrawdownPct'))) " +
                "      as paper_trading_risk_breach_rate " +
                // 浏览器埋点只用于交互观测；收益、回撤和信号 KPI 必须来自服务端自动馈送。
                "  FROM cog_kpi_event WHERE JSONExtractString(extra_json, 'source') != 'CLIENT_INTERACTION'";
        if (!scope.filterClause().isBlank()) {
            sql = sql + " AND " + scope.filterClause();
        }

        try {
            cumulativeKpi = clickHouseJdbcTemplate.query(sql, rs -> {
                if (rs.next()) {
                    return CognitionKpiResponse.builder()
                            .paperTradingSignalCount(rs.getLong("paper_trading_signal_count"))
                            .paperTradingRealtimeCount(rs.getLong("paper_trading_realtime_count"))
                            .paperTradingManualCount(rs.getLong("paper_trading_manual_count"))
                            .paperTradingRealtimeRate(rs.getDouble("paper_trading_realtime_rate"))
                            .paperTradingTraceableCount(rs.getLong("paper_trading_traceable_count"))
                            .paperTradingTraceableRate(rs.getDouble("paper_trading_traceable_rate"))
                            .paperTradingOutcomeCount(rs.getLong("paper_trading_outcome_count"))
                            .paperTradingAvgReturnPct(rs.getDouble("paper_trading_avg_return_pct"))
                            .paperTradingAvgMaxDrawdownPct(rs.getDouble("paper_trading_avg_max_drawdown_pct"))
                            .paperTradingAvgWinRatePct(rs.getDouble("paper_trading_avg_win_rate_pct"))
                            .paperTradingDirectionEvaluatedCount(rs.getLong("paper_trading_direction_evaluated_count"))
                            .paperTradingDirectionHitCount(rs.getLong("paper_trading_direction_hit_count"))
                            .paperTradingDirectionHitRate(rs.getDouble("paper_trading_direction_hit_rate"))
                            .paperTradingRiskEvaluatedCount(rs.getLong("paper_trading_risk_evaluated_count"))
                            .paperTradingRiskBreachCount(rs.getLong("paper_trading_risk_breach_count"))
                            .paperTradingRiskBreachRate(rs.getDouble("paper_trading_risk_breach_rate"))
                            .paperTradingRiskBreachThresholdPct(PAPER_TRADING_RISK_BREACH_THRESHOLD_PCT)
                            .paperTradingOutcomeMode(PAPER_TRADING_OUTCOME_MODE_CUMULATIVE_SNAPSHOT)
                            .paperTradingRiskMetricType(PAPER_TRADING_RISK_METRIC_SNAPSHOT_MAX_DRAWDOWN)
                            .paperTradingScopeSymbol(scope.responseSymbol())
                            .paperTradingScopeFeedMode(scope.responseFeedMode())
                            .paperTradingScopeSignalSource(scope.responseSignalSource())
                            .paperTradingScopeStrategyType(scope.responseStrategyType())
                            .paperTradingScopeInterval(scope.responseInterval())
                            .paperTradingScopeAccountId(scope.responseAccountId())
                            .build();
                }
                return emptyPaperTradingKpi(scope);
            });
            if (cumulativeKpi == null) {
                cumulativeKpi = emptyPaperTradingKpi(scope);
            }
        } catch (Exception e) {
            log.info("从 ClickHouse 查询模拟盘信号 KPI 指标失败，保留其他 KPI 并将模拟盘指标降级为 0: reason={}",
                    exceptionType(e));
            cumulativeKpi = emptyPaperTradingKpi(scope);
        }
        return mergePaperTradingKpi(cumulativeKpi, queryPaperTradingFixedHorizonKpi(scope));
    }

    private CognitionKpiResponse queryPaperTradingFixedHorizonKpi(PaperTradingKpiScope scope) {
        String sql = "SELECT " +
                "    count() as paper_trading_fixed_horizon_outcome_count, " +
                "    if(count() = 0, 0.0, " +
                "      toFloat64(countIf(outcome_label = 'HIT')) / count()) " +
                "      as paper_trading_fixed_horizon_hit_rate, " +
                "    if(count() = 0, 0.0, avg(return_bps)) " +
                "      as paper_trading_fixed_horizon_avg_return_bps, " +
                "    if(count() = 0, 0.0, avg(aligned_return_bps)) " +
                "      as paper_trading_fixed_horizon_avg_aligned_return_bps, " +
                "    if(count() = 0, 0.0, avg(max_adverse_excursion_bps)) " +
                "      as paper_trading_fixed_horizon_avg_mae_bps " +
                "  FROM ads_paper_trading_fixed_horizon_outcome_1m";
        if (!scope.fixedHorizonFilterClause().isBlank()) {
            sql = sql + " WHERE " + scope.fixedHorizonFilterClause();
        }

        try {
            return clickHouseJdbcTemplate.query(sql, rs -> {
                if (rs.next()) {
                    long outcomeCount = rs.getLong("paper_trading_fixed_horizon_outcome_count");
                    return CognitionKpiResponse.builder()
                            .paperTradingFixedHorizonOutcomeCount(outcomeCount)
                            .paperTradingFixedHorizonHitRate(
                                    rs.getDouble("paper_trading_fixed_horizon_hit_rate"))
                            .paperTradingFixedHorizonAvgReturnBps(
                                    rs.getDouble("paper_trading_fixed_horizon_avg_return_bps"))
                            .paperTradingFixedHorizonAvgAlignedReturnBps(
                                    rs.getDouble("paper_trading_fixed_horizon_avg_aligned_return_bps"))
                            .paperTradingFixedHorizonAvgMaeBps(
                                    rs.getDouble("paper_trading_fixed_horizon_avg_mae_bps"))
                            .paperTradingFixedHorizonOutcomeMode(PAPER_TRADING_OUTCOME_MODE_FIXED_HORIZON)
                            .paperTradingFixedHorizonRiskMetricType(
                                    PAPER_TRADING_RISK_METRIC_MAX_ADVERSE_EXCURSION)
                            .paperTradingFixedHorizonReadinessStatus(
                                    outcomeCount > 0
                                            ? PAPER_TRADING_FIXED_HORIZON_STATUS_READY
                                            : PAPER_TRADING_FIXED_HORIZON_STATUS_NO_SAMPLE)
                            .paperTradingFixedHorizonReadinessReason(
                                    outcomeCount > 0
                                            ? PAPER_TRADING_FIXED_HORIZON_REASON_READY
                                            : PAPER_TRADING_FIXED_HORIZON_REASON_NO_SAMPLE)
                            .build();
                }
                return emptyPaperTradingFixedHorizonKpi();
            });
        } catch (Exception e) {
            log.info("从 ClickHouse 查询模拟盘 fixed-horizon KPI 指标失败，保留累计快照指标并将固定窗口指标降级为 0: reason={}",
                    exceptionType(e));
            return unavailablePaperTradingFixedHorizonKpi();
        }
    }

    private CognitionKpiResponse mergePaperTradingKpi(
            CognitionKpiResponse cumulativeKpi,
            CognitionKpiResponse fixedHorizonKpi
    ) {
        return CognitionKpiResponse.builder()
                .paperTradingSignalCount(cumulativeKpi.getPaperTradingSignalCount())
                .paperTradingRealtimeCount(cumulativeKpi.getPaperTradingRealtimeCount())
                .paperTradingManualCount(cumulativeKpi.getPaperTradingManualCount())
                .paperTradingRealtimeRate(cumulativeKpi.getPaperTradingRealtimeRate())
                .paperTradingTraceableCount(cumulativeKpi.getPaperTradingTraceableCount())
                .paperTradingTraceableRate(cumulativeKpi.getPaperTradingTraceableRate())
                .paperTradingOutcomeCount(cumulativeKpi.getPaperTradingOutcomeCount())
                .paperTradingAvgReturnPct(cumulativeKpi.getPaperTradingAvgReturnPct())
                .paperTradingAvgMaxDrawdownPct(cumulativeKpi.getPaperTradingAvgMaxDrawdownPct())
                .paperTradingAvgWinRatePct(cumulativeKpi.getPaperTradingAvgWinRatePct())
                .paperTradingDirectionEvaluatedCount(cumulativeKpi.getPaperTradingDirectionEvaluatedCount())
                .paperTradingDirectionHitCount(cumulativeKpi.getPaperTradingDirectionHitCount())
                .paperTradingDirectionHitRate(cumulativeKpi.getPaperTradingDirectionHitRate())
                .paperTradingRiskEvaluatedCount(cumulativeKpi.getPaperTradingRiskEvaluatedCount())
                .paperTradingRiskBreachCount(cumulativeKpi.getPaperTradingRiskBreachCount())
                .paperTradingRiskBreachRate(cumulativeKpi.getPaperTradingRiskBreachRate())
                .paperTradingRiskBreachThresholdPct(cumulativeKpi.getPaperTradingRiskBreachThresholdPct())
                .paperTradingOutcomeMode(cumulativeKpi.getPaperTradingOutcomeMode())
                .paperTradingRiskMetricType(cumulativeKpi.getPaperTradingRiskMetricType())
                .paperTradingFixedHorizonOutcomeCount(
                        fixedHorizonKpi.getPaperTradingFixedHorizonOutcomeCount())
                .paperTradingFixedHorizonHitRate(fixedHorizonKpi.getPaperTradingFixedHorizonHitRate())
                .paperTradingFixedHorizonAvgReturnBps(
                        fixedHorizonKpi.getPaperTradingFixedHorizonAvgReturnBps())
                .paperTradingFixedHorizonAvgAlignedReturnBps(
                        fixedHorizonKpi.getPaperTradingFixedHorizonAvgAlignedReturnBps())
                .paperTradingFixedHorizonAvgMaeBps(
                        fixedHorizonKpi.getPaperTradingFixedHorizonAvgMaeBps())
                .paperTradingFixedHorizonOutcomeMode(
                        fixedHorizonKpi.getPaperTradingFixedHorizonOutcomeMode())
                .paperTradingFixedHorizonRiskMetricType(
                        fixedHorizonKpi.getPaperTradingFixedHorizonRiskMetricType())
                .paperTradingFixedHorizonReadinessStatus(
                        fixedHorizonKpi.getPaperTradingFixedHorizonReadinessStatus())
                .paperTradingFixedHorizonReadinessReason(
                        fixedHorizonKpi.getPaperTradingFixedHorizonReadinessReason())
                .paperTradingScopeSymbol(cumulativeKpi.getPaperTradingScopeSymbol())
                .paperTradingScopeFeedMode(cumulativeKpi.getPaperTradingScopeFeedMode())
                .paperTradingScopeSignalSource(cumulativeKpi.getPaperTradingScopeSignalSource())
                .paperTradingScopeStrategyType(cumulativeKpi.getPaperTradingScopeStrategyType())
                .paperTradingScopeInterval(cumulativeKpi.getPaperTradingScopeInterval())
                .paperTradingScopeAccountId(cumulativeKpi.getPaperTradingScopeAccountId())
                .build();
    }

    private CognitionKpiResponse emptyPaperTradingKpi(PaperTradingKpiScope scope) {
        return CognitionKpiResponse.builder()
                .paperTradingTraceableCount(0)
                .paperTradingTraceableRate(0.0)
                .paperTradingRiskBreachThresholdPct(PAPER_TRADING_RISK_BREACH_THRESHOLD_PCT)
                .paperTradingOutcomeMode(PAPER_TRADING_OUTCOME_MODE_CUMULATIVE_SNAPSHOT)
                .paperTradingRiskMetricType(PAPER_TRADING_RISK_METRIC_SNAPSHOT_MAX_DRAWDOWN)
                .paperTradingFixedHorizonOutcomeCount(0)
                .paperTradingFixedHorizonHitRate(0.0)
                .paperTradingFixedHorizonAvgReturnBps(0.0)
                .paperTradingFixedHorizonAvgAlignedReturnBps(0.0)
                .paperTradingFixedHorizonAvgMaeBps(0.0)
                .paperTradingFixedHorizonOutcomeMode(PAPER_TRADING_OUTCOME_MODE_FIXED_HORIZON)
                .paperTradingFixedHorizonRiskMetricType(PAPER_TRADING_RISK_METRIC_MAX_ADVERSE_EXCURSION)
                .paperTradingScopeSymbol(scope.responseSymbol())
                .paperTradingScopeFeedMode(scope.responseFeedMode())
                .paperTradingScopeSignalSource(scope.responseSignalSource())
                .paperTradingScopeStrategyType(scope.responseStrategyType())
                .paperTradingScopeInterval(scope.responseInterval())
                .paperTradingScopeAccountId(scope.responseAccountId())
                .build();
    }

    private CognitionKpiResponse emptyPaperTradingFixedHorizonKpi() {
        return CognitionKpiResponse.builder()
                .paperTradingFixedHorizonOutcomeCount(0)
                .paperTradingFixedHorizonHitRate(0.0)
                .paperTradingFixedHorizonAvgReturnBps(0.0)
                .paperTradingFixedHorizonAvgAlignedReturnBps(0.0)
                .paperTradingFixedHorizonAvgMaeBps(0.0)
                .paperTradingFixedHorizonOutcomeMode(PAPER_TRADING_OUTCOME_MODE_FIXED_HORIZON)
                .paperTradingFixedHorizonRiskMetricType(PAPER_TRADING_RISK_METRIC_MAX_ADVERSE_EXCURSION)
                .paperTradingFixedHorizonReadinessStatus(PAPER_TRADING_FIXED_HORIZON_STATUS_NO_SAMPLE)
                .paperTradingFixedHorizonReadinessReason(PAPER_TRADING_FIXED_HORIZON_REASON_NO_SAMPLE)
                .build();
    }

    private CognitionKpiResponse unavailablePaperTradingFixedHorizonKpi() {
        return CognitionKpiResponse.builder()
                .paperTradingFixedHorizonOutcomeCount(0)
                .paperTradingFixedHorizonHitRate(0.0)
                .paperTradingFixedHorizonAvgReturnBps(0.0)
                .paperTradingFixedHorizonAvgAlignedReturnBps(0.0)
                .paperTradingFixedHorizonAvgMaeBps(0.0)
                .paperTradingFixedHorizonOutcomeMode(PAPER_TRADING_OUTCOME_MODE_FIXED_HORIZON)
                .paperTradingFixedHorizonRiskMetricType(PAPER_TRADING_RISK_METRIC_MAX_ADVERSE_EXCURSION)
                .paperTradingFixedHorizonReadinessStatus(PAPER_TRADING_FIXED_HORIZON_STATUS_UNAVAILABLE)
                .paperTradingFixedHorizonReadinessReason(PAPER_TRADING_FIXED_HORIZON_REASON_UNAVAILABLE)
                .build();
    }

    private PaperTradingKpiScope paperTradingKpiScope(
            String symbol,
            String paperTradingFeedMode,
            String paperTradingSignalSource,
            String paperTradingStrategyType,
            String paperTradingInterval,
            String paperTradingAccountId
    ) {
        return new PaperTradingKpiScope(
                normalizeKpiSymbol(symbol),
                normalizePaperTradingFeedMode(paperTradingFeedMode),
                normalizeSafeUpperToken(paperTradingSignalSource),
                normalizeSafeUpperToken(paperTradingStrategyType),
                normalizePaperTradingInterval(paperTradingInterval),
                normalizePaperTradingAccountId(paperTradingAccountId)
        );
    }

    private String normalizeKpiSymbol(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            return null;
        }
        String normalized = symbol.trim().toUpperCase(Locale.ROOT);
        return normalized.matches("[A-Z0-9._:-]{1,40}") ? normalized : null;
    }

    private String normalizePaperTradingFeedMode(String paperTradingFeedMode) {
        if (paperTradingFeedMode == null || paperTradingFeedMode.isBlank()) {
            return null;
        }
        String normalized = paperTradingFeedMode.trim().toUpperCase(Locale.ROOT);
        return PAPER_TRADING_FEED_MODES.contains(normalized) ? normalized : null;
    }

    private String normalizeSafeUpperToken(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        return normalized.matches("[A-Z0-9._:-]{1,40}") ? normalized : null;
    }

    private String normalizePaperTradingInterval(String interval) {
        if (interval == null || interval.isBlank()) {
            return null;
        }
        String normalized = interval.trim().toLowerCase(Locale.ROOT);
        return normalized.matches("[0-9]{1,4}[smhdw]") ? normalized : null;
    }

    private String normalizePaperTradingAccountId(String accountId) {
        if (accountId == null || accountId.isBlank()) {
            return null;
        }
        String normalized = accountId.trim();
        return normalized.matches("[A-Za-z0-9._:-]{1,80}") ? normalized : null;
    }

    private record PaperTradingKpiScope(
            String symbol,
            String feedMode,
            String signalSource,
            String strategyType,
            String interval,
            String accountId
    ) {
        String filterClause() {
            List<String> filters = new java.util.ArrayList<>();
            if (symbol != null) {
                filters.add("symbol = '" + symbol + "'");
            }
            if (feedMode != null) {
                filters.add("JSONExtractString(extra_json, 'feedMode') = '" + feedMode + "'");
            }
            if (signalSource != null) {
                filters.add("JSONExtractString(extra_json, 'signalSource') = '" + signalSource + "'");
            }
            if (strategyType != null) {
                filters.add("JSONExtractString(extra_json, 'strategyType') = '" + strategyType + "'");
            }
            if (interval != null) {
                filters.add("JSONExtractString(extra_json, 'interval') = '" + interval + "'");
            }
            if (accountId != null) {
                filters.add("JSONExtractString(extra_json, 'accountId') = '" + accountId + "'");
            }
            return String.join(" AND ", filters);
        }

        String fixedHorizonFilterClause() {
            List<String> filters = new java.util.ArrayList<>();
            if (symbol != null) {
                filters.add("symbol = '" + symbol + "'");
            }
            if (feedMode != null) {
                filters.add("feed_mode = '" + feedMode + "'");
            }
            if (signalSource != null) {
                filters.add("signal_source = '" + signalSource + "'");
            }
            if (strategyType != null) {
                filters.add("strategy_type = '" + strategyType + "'");
            }
            if (interval != null) {
                filters.add("timeframe = '" + interval + "'");
            }
            if (accountId != null) {
                filters.add("account_id = '" + accountId + "'");
            }
            return String.join(" AND ", filters);
        }

        String responseSymbol() {
            return symbol == null ? PAPER_TRADING_SCOPE_ALL : symbol;
        }

        String responseFeedMode() {
            return feedMode == null ? PAPER_TRADING_SCOPE_ALL : feedMode;
        }

        String responseSignalSource() {
            return signalSource == null ? PAPER_TRADING_SCOPE_ALL : signalSource;
        }

        String responseStrategyType() {
            return strategyType == null ? PAPER_TRADING_SCOPE_ALL : strategyType;
        }

        String responseInterval() {
            return interval == null ? PAPER_TRADING_SCOPE_ALL : interval;
        }

        String responseAccountId() {
            return accountId == null ? PAPER_TRADING_SCOPE_ALL : accountId;
        }
    }

    private static String exceptionType(Throwable failure) {
        return failure == null ? "UnknownFailure" : failure.getClass().getSimpleName();
    }
}
