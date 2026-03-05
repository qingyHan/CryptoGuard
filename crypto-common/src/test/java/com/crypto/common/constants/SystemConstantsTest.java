package com.crypto.common.constants;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("SystemConstants — 系统常量不可变性校验")
class SystemConstantsTest {

    @Test
    @DisplayName("SUPPORTED_SYMBOLS 是不可变List")
    void supportedSymbols_isImmutable() {
        assertThrows(UnsupportedOperationException.class,
                () -> SystemConstants.SUPPORTED_SYMBOLS.add("NEW-TOKEN"));
    }

    @Test
    @DisplayName("SUPPORTED_SYMBOLS 包含预期币对")
    void supportedSymbols_containsExpected() {
        assertTrue(SystemConstants.SUPPORTED_SYMBOLS.contains("BTCUSDT"));
        assertTrue(SystemConstants.SUPPORTED_SYMBOLS.contains("ETHUSDT"));
        assertEquals(8, SystemConstants.SUPPORTED_SYMBOLS.size());
    }

    @Test
    @DisplayName("SUPPORTED_INTERVALS 是不可变List")
    void supportedIntervals_isImmutable() {
        assertThrows(UnsupportedOperationException.class,
                () -> SystemConstants.SUPPORTED_INTERVALS.add("2h"));
    }

    @Test
    @DisplayName("SUPPORTED_INTERVALS 包含预期周期")
    void supportedIntervals_containsExpected() {
        assertTrue(SystemConstants.SUPPORTED_INTERVALS.contains("1m"));
        assertTrue(SystemConstants.SUPPORTED_INTERVALS.contains("1d"));
        assertEquals(6, SystemConstants.SUPPORTED_INTERVALS.size());
    }

    @Test
    @DisplayName("工具类不可实例化")
    void utilityClassNotInstantiable() throws Exception {
        var ctor = SystemConstants.class.getDeclaredConstructor();
        ctor.setAccessible(true);
        var ex = assertThrows(InvocationTargetException.class, ctor::newInstance);
        assertInstanceOf(UnsupportedOperationException.class, ex.getCause());
    }
}
