package com.crypto.collector.service;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class DataCollectorServiceRateTest {

    @Test
    void computeMessagesPerSecondShouldUseRealDelta() {
        double mps = DataCollectorService.computeMessagesPerSecond(120, 220, 1_000, 2_000);
        Assertions.assertEquals(100.0d, mps, 0.0001d);
    }

    @Test
    void computeMessagesPerSecondShouldReturnZeroWhenNoProgress() {
        double noCountDelta = DataCollectorService.computeMessagesPerSecond(200, 200, 1_000, 2_000);
        double noTimeDelta = DataCollectorService.computeMessagesPerSecond(100, 200, 2_000, 2_000);

        Assertions.assertEquals(0.0d, noCountDelta, 0.0001d);
        Assertions.assertEquals(0.0d, noTimeDelta, 0.0001d);
    }
}
