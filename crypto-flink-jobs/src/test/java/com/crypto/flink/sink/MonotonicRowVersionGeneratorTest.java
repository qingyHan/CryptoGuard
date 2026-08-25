package com.crypto.flink.sink;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MonotonicRowVersionGeneratorTest {

    @Test
    void versionShouldIncreaseWithinSameMillisecondAndAcrossClockRollback() {
        MonotonicRowVersionGenerator generator = new MonotonicRowVersionGenerator(7);

        long first = generator.nextVersion(1_700_000_000_000L);
        long second = generator.nextVersion(1_700_000_000_000L);
        long rollback = generator.nextVersion(1_699_999_999_999L);

        assertTrue(second > first);
        assertTrue(rollback > second);
    }

    @Test
    void subtaskBitsShouldProduceStableOrderForSameLogicalTime() {
        long lower = new MonotonicRowVersionGenerator(1).nextVersion(1_700_000_000_000L);
        long higher = new MonotonicRowVersionGenerator(2).nextVersion(1_700_000_000_000L);

        assertTrue(higher > lower);
        assertEquals(1L << 10, higher - lower);
    }

    @Test
    void invalidSubtaskShouldFailFast() {
        assertThrows(IllegalArgumentException.class, () -> new MonotonicRowVersionGenerator(-1));
        assertThrows(IllegalArgumentException.class, () -> new MonotonicRowVersionGenerator(1024));
    }
}
