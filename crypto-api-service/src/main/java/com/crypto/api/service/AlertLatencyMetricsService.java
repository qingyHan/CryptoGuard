package com.crypto.api.service;

import com.crypto.common.entity.AlertRecord;
import com.crypto.common.metrics.RollingLongPercentile;
import com.crypto.common.utils.DateTimeUtil;
import org.springframework.stereotype.Service;

/**
 * 告警触发时间到 API 消费时间的滚动延迟指标。
 *
 * <p>指标只使用真实时间戳样本，保留当前 API 实例最近 512 条告警；没有样本时明确返回
 * unavailable，而不是用固定经验常数伪造延迟。</p>
 */
@Service
public class AlertLatencyMetricsService {

    private static final int WINDOW_SIZE = 512;
    private final RollingLongPercentile sourceToAlertLatency =
            new RollingLongPercentile(WINDOW_SIZE);

    public void record(AlertRecord alertRecord) {
        if (alertRecord == null || alertRecord.getTriggerTime() == null) {
            return;
        }
        long latencyMs = System.currentTimeMillis()
                - DateTimeUtil.utcDateTimeToTimestamp(alertRecord.getTriggerTime());
        if (latencyMs >= 0L) {
            sourceToAlertLatency.record(latencyMs);
        }
    }

    public Long p95Millis() {
        return sourceToAlertLatency.valueAt(0.95d);
    }

    public int sampleCount() {
        return sourceToAlertLatency.sampleCount();
    }
}
