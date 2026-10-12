package com.crypto.common.metrics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RollingLongPercentileTest {

    @Test
    void computesPercentileFromCurrentWindow() {
        RollingLongPercentile window = new RollingLongPercentile(20);
        for (int value = 1; value <= 20; value++) {
            window.record(value);
        }

        assertEquals(19L, window.valueAt(0.95d));
        assertEquals(20, window.sampleCount());
    }

    @Test
    void evictsOldestSamplesWhenCapacityIsReached() {
        RollingLongPercentile window = new RollingLongPercentile(3);
        window.record(1L);
        window.record(2L);
        window.record(3L);
        window.record(100L);

        assertEquals(100L, window.valueAt(0.95d));
        assertEquals(3, window.sampleCount());
    }

    @Test
    void rejectsInvalidInputsAndReportsEmptyWindow() {
        RollingLongPercentile window = new RollingLongPercentile(3);

        assertNull(window.valueAt(0.95d));
        assertThrows(IllegalArgumentException.class, () -> window.record(-1L));
        assertThrows(IllegalArgumentException.class, () -> window.valueAt(0.0d));
    }
}
