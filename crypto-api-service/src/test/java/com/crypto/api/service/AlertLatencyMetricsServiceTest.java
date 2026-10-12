package com.crypto.api.service;

import com.crypto.common.entity.AlertRecord;
import com.crypto.common.utils.DateTimeUtil;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AlertLatencyMetricsServiceTest {

    @Test
    void reportsUnavailableUntilAnObservedAlertArrives() {
        AlertLatencyMetricsService service = new AlertLatencyMetricsService();

        assertNull(service.p95Millis());
        assertEquals(0, service.sampleCount());
    }

    @Test
    void recordsObservedTriggerToConsumerLatency() {
        AlertLatencyMetricsService service = new AlertLatencyMetricsService();
        service.record(AlertRecord.builder()
                .triggerTime(DateTimeUtil.nowUtc().minusSeconds(1))
                .build());

        assertEquals(1, service.sampleCount());
        assertTrue(service.p95Millis() >= 900L);
    }
}
