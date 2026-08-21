package com.crypto.flink.function;

import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertLifecycleStatus;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.flink.model.DepthLiquidityMetrics;
import org.apache.flink.api.common.functions.FlatMapFunction;
import org.apache.flink.util.Collector;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 将一分钟流动性指标转换为低基数、每窗口最多一条的盘口告警。 */
public class DepthLiquidityAlertFunction implements FlatMapFunction<DepthLiquidityMetrics, AlertRecord> {

    private static final long serialVersionUID = 1L;

    private final BigDecimal imbalanceWarning;
    private final BigDecimal imbalanceCritical;
    private final BigDecimal spreadWarning;
    private final BigDecimal spreadCritical;
    private final BigDecimal depthDropWarning;
    private final BigDecimal depthDropCritical;
    private final long minSampleCount;

    private DepthLiquidityAlertFunction(
            BigDecimal imbalanceWarning,
            BigDecimal imbalanceCritical,
            BigDecimal spreadWarning,
            BigDecimal spreadCritical,
            BigDecimal depthDropWarning,
            BigDecimal depthDropCritical,
            long minSampleCount) {
        this.imbalanceWarning = imbalanceWarning;
        this.imbalanceCritical = imbalanceCritical;
        this.spreadWarning = spreadWarning;
        this.spreadCritical = spreadCritical;
        this.depthDropWarning = depthDropWarning;
        this.depthDropCritical = depthDropCritical;
        this.minSampleCount = minSampleCount;
    }

    /** 在创建 Flink 函数前一次性验证所有告警阈值。 */
    public static DepthLiquidityAlertFunction create(
            BigDecimal imbalanceWarning,
            BigDecimal imbalanceCritical,
            BigDecimal spreadWarning,
            BigDecimal spreadCritical,
            BigDecimal depthDropWarning,
            BigDecimal depthDropCritical,
            long minSampleCount) {
        validateThresholdPair("盘口失衡", imbalanceWarning, imbalanceCritical);
        validateThresholdPair("相对价差", spreadWarning, spreadCritical);
        validateThresholdPair("深度下降", depthDropWarning, depthDropCritical);
        if (minSampleCount <= 0L) {
            throw new IllegalArgumentException("最小样本数必须大于 0");
        }
        return new DepthLiquidityAlertFunction(
                imbalanceWarning,
                imbalanceCritical,
                spreadWarning,
                spreadCritical,
                depthDropWarning,
                depthDropCritical,
                minSampleCount);
    }

    @Override
    public void flatMap(DepthLiquidityMetrics metrics, Collector<AlertRecord> out) {
        AlertRecord alert = createAlert(metrics);
        if (alert != null) {
            out.collect(alert);
        }
    }

    /** 纯函数入口，便于在不启动 Flink 集群的情况下验证阈值语义。 */
    public AlertRecord createAlert(DepthLiquidityMetrics metrics) {
        if (metrics == null || metrics.getSampleCount() < minSampleCount) {
            return null;
        }
        BigDecimal imbalance = safe(metrics.getAvgImbalance()).abs();
        BigDecimal spread = safe(metrics.getAvgRelativeSpread());
        BigDecimal depthDrop = safe(metrics.getDepthDropRatio());

        List<String> signalTypes = new ArrayList<>(3);
        if (imbalance.compareTo(imbalanceWarning) >= 0) {
            signalTypes.add("IMBALANCE");
        }
        if (spread.compareTo(spreadWarning) >= 0) {
            signalTypes.add("WIDE_SPREAD");
        }
        if (depthDrop.compareTo(depthDropWarning) >= 0) {
            signalTypes.add("DEPTH_DROP");
        }
        if (signalTypes.isEmpty()) {
            return null;
        }

        boolean critical = imbalance.compareTo(imbalanceCritical) >= 0
                || spread.compareTo(spreadCritical) >= 0
                || depthDrop.compareTo(depthDropCritical) >= 0;
        AlertSeverity severity = critical ? AlertSeverity.CRITICAL : AlertSeverity.HIGH;
        LocalDateTime triggerTime = DateTimeUtil.timestampToUtcDateTime(metrics.getWindowEnd());
        String stableKey = safeString(metrics.getExchange()) + ':'
                + safeString(metrics.getStdSymbol()) + ':' + metrics.getWindowStart();

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("liquiditySignalTypes", List.copyOf(signalTypes));
        metadata.put("windowStart", metrics.getWindowStart());
        metadata.put("windowEnd", metrics.getWindowEnd());
        metadata.put("sampleCount", metrics.getSampleCount());
        metadata.put("avgAbsImbalance", imbalance);
        metadata.put("avgRelativeSpread", spread);
        metadata.put("maxAbsImbalance", safe(metrics.getMaxAbsImbalance()));
        metadata.put("maxRelativeSpread", safe(metrics.getMaxRelativeSpread()));
        metadata.put("depthDropRatio", depthDrop);
        metadata.put("avgBidDepthBaseQty", safe(metrics.getAvgBidDepthBaseQty()));
        metadata.put("avgAskDepthBaseQty", safe(metrics.getAvgAskDepthBaseQty()));
        metadata.put("depthMetricScope", "TOP_N_WITHIN_CONFIGURED_BAND");

        return AlertRecord.builder()
                .alertId("depth-" + UUID.nameUUIDFromBytes(stableKey.getBytes(StandardCharsets.UTF_8)))
                .alertType(AlertType.MARKET_DEPTH_IMBALANCE)
                .symbol(metrics.getStdSymbol())
                .severity(severity)
                .triggerTime(triggerTime)
                .currentPrice(metrics.getLatestMidPrice())
                .message("盘口流动性异常: " + String.join(",", signalTypes))
                .metadata(Map.copyOf(metadata))
                .sourceExchange(metrics.getExchange())
                .lifecycleStatus(AlertLifecycleStatus.OPEN)
                .fingerprint("depth-liquidity:" + safeString(metrics.getExchange())
                        + ':' + safeString(metrics.getStdSymbol()))
                .dedupCount(1)
                .firstSeenAt(triggerTime)
                .lastSeenAt(triggerTime)
                .routingChannel(critical ? "priority" : "realtime")
                .isRead(false)
                .createdAt(triggerTime)
                .updatedAt(triggerTime)
                .build();
    }

    private static void validateThresholdPair(String name, BigDecimal warning, BigDecimal critical) {
        if (warning == null || critical == null || warning.signum() < 0
                || critical.compareTo(warning) < 0) {
            throw new IllegalArgumentException(name + "阈值必须满足 0 <= warning <= critical");
        }
    }

    private static BigDecimal safe(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static String safeString(String value) {
        return value == null ? "" : value;
    }
}
