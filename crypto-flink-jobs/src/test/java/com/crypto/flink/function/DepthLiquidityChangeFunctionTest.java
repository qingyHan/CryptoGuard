package com.crypto.flink.function;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DepthLiquidityChangeFunctionTest {

    @Test
    void 深度下降应返回相对下降比例() {
        assertDecimal("0.25", DepthLiquidityChangeFunction.calculateDropRatio(
                new BigDecimal("100"), new BigDecimal("75")));
    }

    @Test
    void 首个窗口或深度增长应返回零() {
        assertDecimal("0", DepthLiquidityChangeFunction.calculateDropRatio(null, new BigDecimal("75")));
        assertDecimal("0", DepthLiquidityChangeFunction.calculateDropRatio(
                new BigDecimal("75"), new BigDecimal("100")));
    }

    private static void assertDecimal(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual));
    }
}
