package com.crypto.common.constants;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.InvocationTargetException;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("RedisKeys — Redis键构建与参数校验")
class RedisKeysTest {

    // ──────────────────────────────────────────────
    // buildPriceKey
    // ──────────────────────────────────────────────

    @Test
    @DisplayName("buildPriceKey: 正常构建")
    void buildPriceKey_normal() {
        assertEquals("crypto:price:BTC-USDT", RedisKeys.buildPriceKey("BTC-USDT"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  ", "\t"})
    @DisplayName("buildPriceKey: null/空/空白 → IllegalArgumentException")
    void buildPriceKey_invalidSymbol(String symbol) {
        assertThrows(IllegalArgumentException.class, () -> RedisKeys.buildPriceKey(symbol));
    }

    // ──────────────────────────────────────────────
    // buildKlineKey
    // ──────────────────────────────────────────────

    @Test
    @DisplayName("buildKlineKey: 正常构建")
    void buildKlineKey_normal() {
        assertEquals("crypto:kline:ETH-USDT:1m:latest", RedisKeys.buildKlineKey("ETH-USDT", "1m"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @DisplayName("buildKlineKey: symbol无效 → 异常")
    void buildKlineKey_invalidSymbol(String symbol) {
        assertThrows(IllegalArgumentException.class, () -> RedisKeys.buildKlineKey(symbol, "1m"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @DisplayName("buildKlineKey: interval无效 → 异常")
    void buildKlineKey_invalidInterval(String interval) {
        assertThrows(IllegalArgumentException.class, () -> RedisKeys.buildKlineKey("BTC-USDT", interval));
    }

    // ──────────────────────────────────────────────
    // buildStatsKey
    // ──────────────────────────────────────────────

    @Test
    @DisplayName("buildStatsKey: 正常构建")
    void buildStatsKey_normal() {
        assertEquals("crypto:stats:SOL-USDT:5m", RedisKeys.buildStatsKey("SOL-USDT", "5m"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @DisplayName("buildStatsKey: symbol无效 → 异常")
    void buildStatsKey_invalidSymbol(String symbol) {
        assertThrows(IllegalArgumentException.class, () -> RedisKeys.buildStatsKey(symbol, "5m"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @DisplayName("buildStatsKey: timeWindow无效 → 异常")
    void buildStatsKey_invalidTimeWindow(String tw) {
        assertThrows(IllegalArgumentException.class, () -> RedisKeys.buildStatsKey("BTC-USDT", tw));
    }

    // ──────────────────────────────────────────────
    // buildVolumeMaKey
    // ──────────────────────────────────────────────

    @Test
    @DisplayName("buildVolumeMaKey: 正常构建")
    void buildVolumeMaKey_normal() {
        assertEquals("crypto:volume:ma:BNB-USDT:20", RedisKeys.buildVolumeMaKey("BNB-USDT", "20"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @DisplayName("buildVolumeMaKey: symbol无效 → 异常")
    void buildVolumeMaKey_invalidSymbol(String symbol) {
        assertThrows(IllegalArgumentException.class, () -> RedisKeys.buildVolumeMaKey(symbol, "20"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @DisplayName("buildVolumeMaKey: period无效 → 异常")
    void buildVolumeMaKey_invalidPeriod(String period) {
        assertThrows(IllegalArgumentException.class, () -> RedisKeys.buildVolumeMaKey("BTC-USDT", period));
    }

    // ──────────────────────────────────────────────
    // 不可实例化
    // ──────────────────────────────────────────────

    @Test
    @DisplayName("工具类不可实例化")
    void utilityClassNotInstantiable() throws Exception {
        var ctor = RedisKeys.class.getDeclaredConstructor();
        ctor.setAccessible(true);
        var ex = assertThrows(InvocationTargetException.class, ctor::newInstance);
        assertInstanceOf(UnsupportedOperationException.class, ex.getCause());
    }
}
