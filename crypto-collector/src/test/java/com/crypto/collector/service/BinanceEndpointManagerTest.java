package com.crypto.collector.service;

import com.crypto.collector.config.BinanceProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Isolated
class BinanceEndpointManagerTest {

    private BinanceEndpointManager manager;
    private BinanceProperties props;
    private SymbolMappingClient mappingClient;

    @BeforeEach
    void setUp() {
        props = new BinanceProperties();
        props.setBaseUrl("wss://stream.binance.com:9443");
        props.setFallbackBaseUrls(List.of("wss://stream.binance.us:9443"));
        props.setEndpointPenaltyMs(300_000);
        props.setSymbolEndpointPenaltyMs(900_000);
        props.setSymbolRetryBackoffBaseMs(30_000);
        props.setSymbolRetryBackoffMaxMs(600_000);
        props.setSymbolAvailabilityStaleThreshold(3);
        props.setSymbolAvailabilitySuppressMs(1_800_000);

        mappingClient = mock(SymbolMappingClient.class);
        manager = new BinanceEndpointManager(props, mappingClient);
    }

    @Test
    void subscriptionsUseTheSameRawIdentityRegardlessOfJvmLanguage() {
        Locale previous = Locale.getDefault();
        Locale display = Locale.getDefault(Locale.Category.DISPLAY);
        Locale format = Locale.getDefault(Locale.Category.FORMAT);
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            assertEquals("LINKUSDT", manager.normalizeBinanceSubscriptionSymbol("link/usdt"));
            assertEquals("wss://stream.binance.com:9443/ws/linkusdt@trade",
                    manager.buildWsUrl("wss://stream.binance.com:9443", "LINK_USDT"));
        } finally {
            Locale.setDefault(previous);
            Locale.setDefault(Locale.Category.DISPLAY, display);
            Locale.setDefault(Locale.Category.FORMAT, format);
        }
    }

    @ParameterizedTest
    @CsvSource({"ETHDAI, ETH-DAI", "BTCBUSD, BTC-BUSD", "ETHTUSD, ETH-TUSD", "LINKUSDC, LINK-USDC"})
    void suppressionAndRecoveryShareTheEventIdentityWhenMappingIsUnavailable(String raw, String standard) {
        props.setSymbolAvailabilityStaleThreshold(1);

        manager.markSymbolStale(raw, null);
        assertTrue(manager.isSourceSuppressedForSymbol(standard));
        manager.markSymbolFresh(raw, standard);
        assertFalse(manager.isSourceSuppressedForSymbol(standard));
    }

    // ========== buildWsUrl ==========

    @Test
    void buildWsUrl_withoutTrailingSlash() {
        String url = manager.buildWsUrl("wss://stream.binance.com:9443", "BTC-USDT");
        assertEquals("wss://stream.binance.com:9443/ws/btcusdt@trade", url);
    }

    @Test
    void buildWsUrl_withTrailingSlash() {
        String url = manager.buildWsUrl("wss://stream.binance.com:9443/", "BTC-USDT");
        assertEquals("wss://stream.binance.com:9443/ws/btcusdt@trade", url);
    }

    @Test
    void buildWsUrl_withMultipleSymbols_usesCombinedStream() {
        String url = manager.buildWsUrl("wss://stream.binance.com:9443", List.of("BTC-USDT", "ETH-USDT"));
        assertEquals("wss://stream.binance.com:9443/stream?streams=btcusdt@trade/ethusdt@trade", url);
    }

    @Test
    void endpointCandidatesDoNotMixBinanceUsIntoGlobalSource() {
        List<String> candidates = manager.buildEndpointCandidatesForSymbol("BTCUSDT");

        assertTrue(candidates.stream().noneMatch(url -> url.contains("binance.us")));
        assertTrue(candidates.stream().anyMatch(url -> url.contains("stream.binance.com")));
    }

    // ========== normalizeToStdSymbol ==========

    @Test
    void normalizeToStdSymbol_btcusdt_returnsBTC_USDT() {
        assertEquals("BTC-USDT", BinanceEndpointManager.normalizeToStdSymbol("btcusdt"));
    }

    @Test
    void normalizeToStdSymbol_withUnderscore_convertsToDash() {
        assertEquals("BTC-USDT", BinanceEndpointManager.normalizeToStdSymbol("BTC_USDT"));
    }

    @Test
    void normalizeToStdSymbol_alreadyDash_unchanged() {
        assertEquals("BTC-USDT", BinanceEndpointManager.normalizeToStdSymbol("BTC-USDT"));
    }

    @Test
    void normalizeToStdSymbol_ethbtc_returnsETH_BTC() {
        assertEquals("ETH-BTC", BinanceEndpointManager.normalizeToStdSymbol("ETHBTC"));
    }

    @Test
    void normalizeToStdSymbol_null_returnsNull() {
        assertNull(BinanceEndpointManager.normalizeToStdSymbol(null));
    }

    @Test
    void normalizeToStdSymbol_blank_returnsNull() {
        assertNull(BinanceEndpointManager.normalizeToStdSymbol("  "));
    }

    @Test
    void normalizeToStdSymbol_usdc_pair() {
        assertEquals("BTC-USDC", BinanceEndpointManager.normalizeToStdSymbol("BTCUSDC"));
    }

    @Test
    void normalizeToStdSymbol_ethPair() {
        assertEquals("ADA-ETH", BinanceEndpointManager.normalizeToStdSymbol("ADAETH"));
    }

    // ========== normalizeBinanceSubscriptionSymbol ==========

    @Test
    void normalizeBinanceSubscriptionSymbol_removeDashUppercase() {
        assertEquals("BTCUSDT", manager.normalizeBinanceSubscriptionSymbol("btc-usdt"));
    }

    @Test
    void normalizeBinanceSubscriptionSymbol_null_returnsEmpty() {
        assertEquals("", manager.normalizeBinanceSubscriptionSymbol(null));
    }

    // ========== markEndpointSuccess ==========

    @Test
    void markEndpointSuccess_clearsFailuresAndSetPreferred() {
        manager.markEndpointSuccess("BTC-USDT", "wss://stream.binance.com:9443");

        // After success, endpoint should be allowed
        assertTrue(manager.isEndpointAllowedForSymbol("BTC-USDT", "wss://stream.binance.com:9443"));

        // Preferred endpoint shows up first in candidates
        List<String> candidates = manager.buildEndpointCandidatesForSymbol("BTC-USDT");
        assertEquals("wss://stream.binance.com:9443", candidates.get(0));
    }

    @Test
    void markEndpointSuccess_nullSymbol_noException() {
        assertDoesNotThrow(() -> manager.markEndpointSuccess(null, "wss://test"));
    }

    // ========== markEndpointFailure ==========

    @Test
    void markEndpointFailure_regionalRestriction_penalizesGlobally() {
        manager.markEndpointFailure("BTC-USDT", "wss://blocked",
                new RuntimeException("Status code 451 unavailable"));

        // Endpoint should be blocked globally, not just for BTC-USDT
        assertFalse(manager.isEndpointAllowedForSymbol("ETH-USDT", "wss://blocked"));
    }

    @Test
    void markEndpointFailure_symbolConstraint_penalizesPerSymbol() {
        manager.markEndpointFailure("BTC-USDT", "wss://endpoint",
                new RuntimeException("Invalid symbol"));

        // Should be blocked for BTC-USDT
        assertFalse(manager.isEndpointAllowedForSymbol("BTC-USDT", "wss://endpoint"));
        // But NOT blocked for other symbols
        assertTrue(manager.isEndpointAllowedForSymbol("ETH-USDT", "wss://endpoint"));
    }

    // ========== isEndpointAllowedForSymbol ==========

    @Test
    void isEndpointAllowedForSymbol_noPenalty_returnsTrue() {
        assertTrue(manager.isEndpointAllowedForSymbol("BTC-USDT", "wss://clean-endpoint"));
    }

    // ========== reconnect backoff ==========

    @Test
    void scheduleReconnectBackoff_createsBackoffPeriod() {
        when(mappingClient.mapStdSymbol(anyString(), anyString())).thenReturn(null);

        manager.scheduleReconnectBackoff("BTCUSDT");
        assertTrue(manager.isReconnectBackoffActive("BTCUSDT"));
        assertTrue(manager.remainingReconnectBackoffMs("BTCUSDT") > 0);
    }

    @Test
    void isReconnectBackoffActive_noSchedule_returnsFalse() {
        assertFalse(manager.isReconnectBackoffActive("UNKNOWN"));
    }

    @Test
    void remainingReconnectBackoffMs_noSchedule_returnsZero() {
        assertEquals(0L, manager.remainingReconnectBackoffMs("UNKNOWN"));
    }

    // ========== markSymbolStale / markSymbolFresh ==========

    @Test
    void markSymbolStale_belowThreshold_noSuppression() {
        // Threshold is 3, marking once shouldn't suppress
        manager.markSymbolStale("btcusdt", "BTC-USDT");
        assertFalse(manager.isSourceSuppressedForSymbol("BTC-USDT"));
    }

    @Test
    void markSymbolStale_atThreshold_suppressesSource() {
        when(mappingClient.mapStdSymbol(anyString(), anyString())).thenReturn(null);

        // Mark stale 3 times (= threshold)
        manager.markSymbolStale("btcusdt", "BTC-USDT");
        manager.markSymbolStale("btcusdt", "BTC-USDT");
        manager.markSymbolStale("btcusdt", "BTC-USDT");

        assertTrue(manager.isSourceSuppressedForSymbol("BTC-USDT"));
    }

    @Test
    void markSymbolFresh_resetsStaleCycleAndSuppression() {
        when(mappingClient.mapStdSymbol(anyString(), anyString())).thenReturn(null);

        // Suppress via stale threshold
        for (int i = 0; i < 3; i++) {
            manager.markSymbolStale("btcusdt", "BTC-USDT");
        }
        assertTrue(manager.isSourceSuppressedForSymbol("BTC-USDT"));

        // Fresh should clear
        manager.markSymbolFresh("btcusdt", "BTC-USDT");
        assertFalse(manager.isSourceSuppressedForSymbol("BTC-USDT"));
    }

    // ========== clearAll ==========

    @Test
    void clearAll_emptiesAllMaps() {
        manager.markEndpointSuccess("BTC-USDT", "wss://test");
        manager.clearAllState();

        // After clear, no preferred endpoint
        List<String> candidates = manager.buildEndpointCandidatesForSymbol("BTC-USDT");
        // Should still include default endpoints, but not the preferred one first
        assertFalse(candidates.isEmpty());
    }

    // ========== isSourceSuppressedForSymbol ==========

    @Test
    void isSourceSuppressedForSymbol_null_returnsFalse() {
        assertFalse(manager.isSourceSuppressedForSymbol(null));
    }

    @Test
    void isSourceSuppressedForSymbol_notSuppressed_returnsFalse() {
        assertFalse(manager.isSourceSuppressedForSymbol("ETH-USDT"));
    }
}
