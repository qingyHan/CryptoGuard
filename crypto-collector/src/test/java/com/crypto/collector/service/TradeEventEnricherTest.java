package com.crypto.collector.service;

import com.crypto.common.entity.TradeEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("TradeEventEnricher — 交易事件清洗与富化")
class TradeEventEnricherTest {

    @Mock
    private SymbolMappingClient symbolMappingClient;

    private TradeEventEnricher enricher;

    @BeforeEach
    void setUp() {
        enricher = new TradeEventEnricher(symbolMappingClient);
    }

    // ──────────────────────────────────────────────
    // enrich()
    // ──────────────────────────────────────────────

    @Test
    @DisplayName("enrich: null事件返回false")
    void enrich_nullEvent_returnsFalse() {
        assertFalse(enricher.enrich(null));
    }

    @Test
    @DisplayName("enrich: symbol为null时返回false")
    void enrich_nullSymbol_returnsFalse() {
        TradeEvent event = TradeEvent.builder()
                .sourceExchange("binance")
                .price(new BigDecimal("100"))
                .quantity(new BigDecimal("1"))
                .build();
        // symbolMappingClient returns null → symbol stays null → false
        assertFalse(enricher.enrich(event));
    }

    @Test
    @DisplayName("enrich: 正常事件返回true并设置dqScore")
    void enrich_validEvent_setsFieldsAndReturnsTrue() {
        when(symbolMappingClient.mapStdSymbol("binance", "BTCUSDT"))
                .thenReturn("BTC-USDT");

        TradeEvent event = TradeEvent.builder()
                .sourceExchange("BINANCE")
                .sourceSymbol("BTCUSDT")
                .symbol("BTCUSDT")
                .price(new BigDecimal("67000"))
                .quantity(new BigDecimal("0.5"))
                .latencyMs(200L)
                .build();

        assertTrue(enricher.enrich(event));
        assertEquals("binance", event.getSourceExchange());
        assertEquals("BTC-USDT", event.getSymbol());
        assertNotNull(event.getDqScore());
    }

    @Test
    @DisplayName("enrich: eventType为空时默认设置为trade")
    void enrich_blankEventType_defaultsToTrade() {
        when(symbolMappingClient.mapStdSymbol("okx", "ETHUSDT"))
                .thenReturn("ETH-USDT");

        TradeEvent event = TradeEvent.builder()
                .sourceExchange("okx")
                .sourceSymbol("ETHUSDT")
                .symbol("ETHUSDT")
                .eventType("")
                .price(new BigDecimal("3500"))
                .quantity(new BigDecimal("10"))
                .build();

        assertTrue(enricher.enrich(event));
        assertEquals("trade", event.getEventType());
    }

    @Test
    @DisplayName("enrich: sourceSymbol映射失败回退到symbol映射")
    void enrich_fallbackToSymbolMapping() {
        when(symbolMappingClient.mapStdSymbol("binance", "SRC123"))
                .thenReturn(null);
        when(symbolMappingClient.mapStdSymbol("binance", "BTCUSDT"))
                .thenReturn("BTC-USDT");

        TradeEvent event = TradeEvent.builder()
                .sourceExchange("binance")
                .sourceSymbol("SRC123")
                .symbol("BTCUSDT")
                .price(new BigDecimal("67000"))
                .quantity(new BigDecimal("0.5"))
                .build();

        assertTrue(enricher.enrich(event));
        assertEquals("BTC-USDT", event.getSymbol());
    }

    @Test
    @DisplayName("enrich: 映射关闭时仍将原始符号归一化")
    void enrich_normalizesRawSymbolWithoutMapping() {
        when(symbolMappingClient.mapStdSymbol("binance", "BTCUSDT")).thenReturn(null);

        TradeEvent event = TradeEvent.builder()
                .sourceExchange("binance")
                .sourceSymbol("BTCUSDT")
                .symbol("BTCUSDT")
                .price(new BigDecimal("67000"))
                .quantity(new BigDecimal("0.5"))
                .build();

        assertTrue(enricher.enrich(event));
        assertEquals("BTC-USDT", event.getSymbol());
    }

    @Test
    @DisplayName("enrich: 无法识别的符号拒绝进入标准事件流")
    void enrich_rejectsMalformedSymbol() {
        when(symbolMappingClient.mapStdSymbol("binance", "UNKNOWN")).thenReturn(null);

        TradeEvent event = TradeEvent.builder()
                .sourceExchange("binance")
                .sourceSymbol("UNKNOWN")
                .symbol("UNKNOWN")
                .price(new BigDecimal("1"))
                .quantity(new BigDecimal("1"))
                .build();

        assertFalse(enricher.enrich(event));
    }

    // ──────────────────────────────────────────────
    // normalizeSource()
    // ──────────────────────────────────────────────

    @Nested
    @DisplayName("normalizeSource")
    class NormalizeSourceTests {

        @ParameterizedTest
        @NullAndEmptySource
        @DisplayName("null/空串返回null并由上游丢弃")
        void nullOrEmpty_returnsNull(String input) {
            assertNull(enricher.normalizeSource(input));
        }

        @ParameterizedTest
        @CsvSource({
                "OKX,      okx",
                "Binance,  binance",
                "BYBIT,    bybit",
                "okx,      okx",
                "  BINANCE , binance",
        })
        @DisplayName("已知交易所标准化")
        void knownExchanges(String input, String expected) {
            assertEquals(expected, enricher.normalizeSource(input));
        }

        @Test
        @DisplayName("未知交易所返回null")
        void unknownExchange_returnsNull() {
            assertNull(enricher.normalizeSource("coinbase"));
        }
    }

    // ──────────────────────────────────────────────
    // computeDqScore()
    // ──────────────────────────────────────────────

    @Nested
    @DisplayName("computeDqScore — 数据质量评分")
    class DqScoreTests {

        @Test
        @DisplayName("price为null → 返回0")
        void nullPrice_returnsZero() {
            TradeEvent event = TradeEvent.builder()
                    .quantity(new BigDecimal("1"))
                    .build();
            assertEquals(BigDecimal.ZERO, enricher.computeDqScore(event));
        }

        @Test
        @DisplayName("quantity ≤ 0 → 返回0")
        void zeroQuantity_returnsZero() {
            TradeEvent event = TradeEvent.builder()
                    .price(new BigDecimal("100"))
                    .quantity(BigDecimal.ZERO)
                    .build();
            assertEquals(BigDecimal.ZERO, enricher.computeDqScore(event));
        }

        @Test
        @DisplayName("延迟 < 500ms → 满分1.0")
        void lowLatency_fullScore() {
            TradeEvent event = TradeEvent.builder()
                    .price(new BigDecimal("100"))
                    .quantity(new BigDecimal("10"))
                    .latencyMs(100L)
                    .build();
            assertEquals(new BigDecimal("1.0000"), enricher.computeDqScore(event));
        }

        @Test
        @DisplayName("延迟 600ms → 500ms 起线性扣分，扣0.02（N-15 起不再是阶梯）")
        void mediumLowLatency_penaltyLow() {
            TradeEvent event = TradeEvent.builder()
                    .price(new BigDecimal("100"))
                    .quantity(new BigDecimal("10"))
                    .latencyMs(600L)
                    .build();
            assertEquals(new BigDecimal("0.9800"), enricher.computeDqScore(event));
        }

        @Test
        @DisplayName("延迟 1500ms → 扣0.20")
        void mediumHighLatency_penaltyMedium() {
            TradeEvent event = TradeEvent.builder()
                    .price(new BigDecimal("100"))
                    .quantity(new BigDecimal("10"))
                    .latencyMs(1500L)
                    .build();
            assertEquals(new BigDecimal("0.8000"), enricher.computeDqScore(event));
        }

        @Test
        @DisplayName("延迟 3000ms → 超过 2s 继续线性扣分，低于旧的 0.7 封底")
        void highLatency_penaltyHigh() {
            TradeEvent event = TradeEvent.builder()
                    .price(new BigDecimal("100"))
                    .quantity(new BigDecimal("10"))
                    .latencyMs(3000L)
                    .build();
            assertEquals(new BigDecimal("0.6941"), enricher.computeDqScore(event));
        }

        @Test
        @DisplayName("latencyMs为null → 视为0延迟 → 满分")
        void nullLatency_fullScore() {
            TradeEvent event = TradeEvent.builder()
                    .price(new BigDecimal("100"))
                    .quantity(new BigDecimal("10"))
                    .build();
            assertEquals(new BigDecimal("1.0000"), enricher.computeDqScore(event));
        }
    }
}
