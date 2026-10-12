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
        assertEquals("crypto:kline:event-time:ETH-USDT:1m",
                RedisKeys.buildKlineEventTimeKey("ETH-USDT", "1m"));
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
        assertThrows(IllegalArgumentException.class,
                () -> RedisKeys.buildKlineEventTimeKey("BTC-USDT", interval));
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

    @Test
    @DisplayName("信任分与偏离信号使用统一跨模块键")
    void buildTrustKeys_normal() {
        assertEquals("cognition:trust:binance:BTC-USDT",
                RedisKeys.buildTrustScoreKey(" BINANCE ", "BTC-USDT"));
        assertEquals("cognition:trust:deviation:bybit:ETH-USDT",
                RedisKeys.buildTrustDeviationKey("bybit", "ETH-USDT"));
    }

    @Test
    @DisplayName("跨模块行情与来源健康键由公共契约统一构建")
    void buildCrossModuleMarketAndHealthKeys_normal() {
        assertEquals("market:source:binance:BTC-USDT",
                RedisKeys.buildMarketSourceStateKey(" BINANCE ", "BTC-USDT"));
        assertEquals("market:price:binance:BTC-USDT",
                RedisKeys.buildMarketSourcePriceKey("binance", "BTC-USDT"));
        assertEquals("market:dq:binance:BTC-USDT",
                RedisKeys.buildMarketSourceDqKey("binance", "BTC-USDT"));
        assertEquals("market:fused:BTC-USDT", RedisKeys.buildMarketFusedStateKey("BTC-USDT"));
        assertEquals("market:price:fused:BTC-USDT", RedisKeys.buildMarketFusedPriceKey("BTC-USDT"));
        assertEquals("monitor:source:last_seen:okx", RedisKeys.buildSourceLastSeenKey("OKX"));
        assertEquals("monitor:source:last_seen:okx:BTC-USDT",
                RedisKeys.buildSourceLastSeenKey("okx", "BTC-USDT"));
        assertEquals("monitor:source:health:symbol:BTC-USDT",
                RedisKeys.buildSourceHealthSymbolKey("BTC-USDT"));
        assertEquals("monitor:source:coverage:symbol:BTC-USDT",
                RedisKeys.buildSourceCoverageSymbolKey("BTC-USDT"));
        assertEquals("monitor:source:degraded:symbol:BTC-USDT",
                RedisKeys.buildSourceDegradedSymbolKey("BTC-USDT"));
    }

    @Test
    @DisplayName("跨模块监控分桶键由公共契约统一构建")
    void buildCrossModuleMonitorKeys_normal() {
        assertEquals("monitor:kafka:topic:crypto-trades:messages_received",
                RedisKeys.buildKafkaTopicMetricKey("crypto-trades", "messages_received"));
        assertEquals("monitor:flink:subtask:2:last_update",
                RedisKeys.buildFlinkSubtaskMetricKey(2, "last_update"));
        assertEquals("monitor:clickhouse:subtask:3:writes_per_second",
                RedisKeys.buildClickHouseSubtaskMetricKey(3, "writes_per_second"));
        assertEquals("monitor:throughput:subtask:1:latest",
                RedisKeys.buildThroughputSubtaskLatestKey(1));
        assertEquals("monitor:throughput:subtask:1:1700000000",
                RedisKeys.buildThroughputSubtaskHistoryKey(1, 1_700_000_000L));
        assertThrows(IllegalArgumentException.class,
                () -> RedisKeys.buildFlinkSubtaskMetricKey(-1, "last_update"));
        assertThrows(IllegalArgumentException.class,
                () -> RedisKeys.buildKafkaTopicMetricKey("crypto-trades", "bad:metric"));
        assertEquals("okx:ticker:BTC-USDT", RedisKeys.buildOkxTickerKey("BTC-USDT"));
        assertEquals("strategy:cooldown:7:BTC-USDT:PRICE_ALERT",
                RedisKeys.buildStrategyCooldownKey("7:BTC-USDT:PRICE_ALERT"));
        assertEquals("monitor:model:gate:current:BTC-USDT",
                RedisKeys.buildModelGateCurrentKey("BTC-USDT"));
        assertEquals("monitor:model:gate:audit", RedisKeys.MODEL_GATE_AUDIT);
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
