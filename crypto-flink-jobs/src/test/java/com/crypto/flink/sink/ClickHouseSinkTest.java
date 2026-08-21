package com.crypto.flink.sink;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ClickHouseSinkTest {

    @Test
    void safeDecimalShouldPreservePlainValueAndClampBothDirections() {
        BigDecimal max = new BigDecimal("100.00000000");

        assertEquals(new BigDecimal("12.300"),
                ClickHouseSink.ClickHouseSinkWriter.safeDecimal(new BigDecimal("1.2300E+1"), max));
        assertEquals(max,
                ClickHouseSink.ClickHouseSinkWriter.safeDecimal(new BigDecimal("101"), max));
        assertEquals(max.negate(),
                ClickHouseSink.ClickHouseSinkWriter.safeDecimal(new BigDecimal("-101"), max));
        assertEquals(BigDecimal.ZERO,
                ClickHouseSink.ClickHouseSinkWriter.safeDecimal(null, max));
    }
}
