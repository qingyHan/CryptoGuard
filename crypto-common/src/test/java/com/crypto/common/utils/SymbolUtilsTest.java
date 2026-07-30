package com.crypto.common.utils;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;

import static org.junit.jupiter.api.Assertions.*;

/**
 * SymbolUtils 单元测试
 */
@DisplayName("SymbolUtils — 交易对符号标准化")
class SymbolUtilsTest {

    // ========== normalizeSymbol ==========

    @ParameterizedTest
    @NullAndEmptySource
    @DisplayName("normalizeSymbol: null/空串返回原值")
    void normalizeSymbol_nullOrEmpty(String input) {
        assertEquals(input, SymbolUtils.normalizeSymbol(input));
    }

    @ParameterizedTest
    @CsvSource({
            "btcusdt,    BTC-USDT",
            "ETHUSDT,    ETH-USDT",
            "solusdc,    SOL-USDC",
            "bnbbtc,     BNB-BTC",
            "ethbtc,     ETH-BTC",
            "btcbusd,    BTC-BUSD",
            "BTC-USDT,   BTC-USDT",
            "btc-usdt,   BTC-USDT",
            "btc_usdt,   BTC-USDT",
            "btc/usdt,   BTC-USDT",
    })
    @DisplayName("normalizeSymbol: 各种格式标准化")
    void normalizeSymbol_variants(String input, String expected) {
        assertEquals(expected, SymbolUtils.normalizeSymbol(input));
    }

    @Test
    @DisplayName("normalizeSymbol: 无法识别的直接大写")
    void normalizeSymbol_unknown_returnsUpper() {
        assertEquals("XYZABC", SymbolUtils.normalizeSymbol("xyzabc"));
    }

    // ========== toRawSymbol ==========

    @Test
    @DisplayName("toRawSymbol: null → 空字符串")
    void toRawSymbol_null() {
        assertEquals("", SymbolUtils.toRawSymbol(null));
    }

    @Test
    @DisplayName("toRawSymbol: BTC-USDT → BTCUSDT")
    void toRawSymbol_standard() {
        assertEquals("BTCUSDT", SymbolUtils.toRawSymbol("BTC-USDT"));
        assertEquals("BTCUSDT", SymbolUtils.toRawSymbol("BTC_USDT"));
        assertEquals("BTCUSDT", SymbolUtils.toRawSymbol("BTC/USDT"));
    }

    @Test
    @DisplayName("toRawSymbol: 无分隔符保持不变")
    void toRawSymbol_noDash() {
        assertEquals("BTCUSDT", SymbolUtils.toRawSymbol("BTCUSDT"));
    }
}
