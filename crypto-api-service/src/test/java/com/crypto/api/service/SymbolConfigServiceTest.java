package com.crypto.api.service;

import com.crypto.api.entity.InstrumentDim;
import com.crypto.api.entity.SymbolConfig;
import com.crypto.api.repository.InstrumentDimMapper;
import com.crypto.api.repository.SymbolConfigMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Isolated;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@Isolated
class SymbolConfigServiceTest {

    @Mock
    private SymbolConfigMapper symbolConfigMapper;

    @Mock
    private InstrumentDimMapper instrumentDimMapper;

    private SymbolConfigService symbolConfigService;

    @BeforeEach
    void setUp() {
        symbolConfigService = new SymbolConfigService();
        ReflectionTestUtils.setField(symbolConfigService, "symbolConfigMapper", symbolConfigMapper);
        ReflectionTestUtils.setField(symbolConfigService, "instrumentDimMapper", instrumentDimMapper);
    }

    @Test
    void missingCandidateFilterUsesTheSameIdentityAcrossJvmLanguages() {
        when(symbolConfigMapper.selectList(any())).thenReturn(List.of(
                SymbolConfig.builder().symbol("link-usdt").build()));
        when(instrumentDimMapper.selectList(any())).thenReturn(List.of(
                InstrumentDim.builder().exchange("binance").stdSymbol("LINK-USDT")
                        .baseCurrency("LINK").quoteCurrency("USDT").status(1).build(),
                InstrumentDim.builder().exchange("binance").stdSymbol("BTC-USDT")
                        .baseCurrency("BTC").quoteCurrency("USDT").status(1).build()));
        Locale previous = Locale.getDefault();
        Locale display = Locale.getDefault(Locale.Category.DISPLAY);
        Locale format = Locale.getDefault(Locale.Category.FORMAT);
        try {
            for (Locale locale : List.of(Locale.US, Locale.forLanguageTag("tr-TR"))) {
                Locale.setDefault(locale);
                var rows = symbolConfigService.getCandidateSymbols(true, "usdt", null, 1, true);
                Assertions.assertEquals(List.of("BTC-USDT"), rows.stream().map(row -> row.get("symbol")).toList());
            }
        } finally {
            Locale.setDefault(previous);
            Locale.setDefault(Locale.Category.DISPLAY, display);
            Locale.setDefault(Locale.Category.FORMAT, format);
        }
    }

    @Test
    void validateCandidateSymbolShouldSupportUsdcNormalization() {
        when(instrumentDimMapper.selectList(any())).thenReturn(List.of(
                InstrumentDim.builder()
                        .exchange("okx")
                        .sourceSymbol("BTC-USDC")
                        .stdSymbol("BTC-USDC")
                        .baseCurrency("BTC")
                        .quoteCurrency("USDC")
                        .status(1)
                        .build(),
                InstrumentDim.builder()
                        .exchange("binance")
                        .sourceSymbol("BTCUSDC")
                        .stdSymbol("BTC-USDC")
                        .baseCurrency("BTC")
                        .quoteCurrency("USDC")
                        .status(1)
                        .build()));
        when(symbolConfigMapper.selectOne(any())).thenReturn(null);

        SymbolConfigService.SymbolValidationResult result = symbolConfigService
                .validateCandidateSymbol("btcusdc", "USDC");
        Assertions.assertTrue(result.valid());
        Assertions.assertEquals("BTC-USDC", result.symbol());
        Assertions.assertEquals("USDC", result.quoteCurrency());
        Assertions.assertEquals(2, result.exchangeCount());
    }

    @Test
    void validateCandidateSymbolShouldRejectUnknownSymbol() {
        when(instrumentDimMapper.selectList(any())).thenReturn(List.of());

        SymbolConfigService.SymbolValidationResult result = symbolConfigService
                .validateCandidateSymbol("FAKEUSDC", "USDC");
        Assertions.assertFalse(result.valid());
        Assertions.assertTrue(result.message().contains("映射中心不存在"));
    }

    @Test
    void getSupportedQuoteCurrenciesShouldIncludeUsdcAndUsdt() {
        when(instrumentDimMapper.selectList(any())).thenReturn(List.of(
                InstrumentDim.builder()
                        .exchange("okx")
                        .sourceSymbol("BTC-USDT")
                        .stdSymbol("BTC-USDT")
                        .baseCurrency("BTC")
                        .quoteCurrency("USDT")
                        .status(1)
                        .build(),
                InstrumentDim.builder()
                        .exchange("okx")
                        .sourceSymbol("BTC-USDC")
                        .stdSymbol("BTC-USDC")
                        .baseCurrency("BTC")
                        .quoteCurrency("USDC")
                        .status(1)
                        .build(),
                InstrumentDim.builder()
                        .exchange("binance")
                        .sourceSymbol("ETHUSDC")
                        .stdSymbol("ETH-USDC")
                        .baseCurrency("ETH")
                        .quoteCurrency("USDC")
                        .status(1)
                        .build(),
                InstrumentDim.builder()
                        .exchange("binance")
                        .sourceSymbol("ETHBTC")
                        .stdSymbol("ETH-BTC")
                        .baseCurrency("ETH")
                        .quoteCurrency("BTC")
                        .status(1)
                        .build(),
                InstrumentDim.builder()
                        .exchange("bybit")
                        .sourceSymbol("BNBETH")
                        .stdSymbol("BNB-ETH")
                        .baseCurrency("BNB")
                        .quoteCurrency("ETH")
                        .status(1)
                        .build()));

        List<Map<String, Object>> rows = symbolConfigService.getSupportedQuoteCurrencies(true);
        Map<String, Map<String, Object>> byQuote = rows.stream()
                .collect(Collectors.toMap(
                        item -> String.valueOf(item.get("quoteCurrency")),
                        item -> item));

        Assertions.assertTrue(byQuote.containsKey("USDT"));
        Assertions.assertTrue(byQuote.containsKey("USDC"));
        Assertions.assertTrue(byQuote.containsKey("BTC"));
        Assertions.assertTrue(byQuote.containsKey("ETH"));
        Assertions.assertEquals(1L, ((Number) byQuote.get("USDT").get("symbolCount")).longValue());
        Assertions.assertEquals(2L, ((Number) byQuote.get("USDC").get("symbolCount")).longValue());
    }

    @Test
    void validateCandidateSymbolShouldSupportBtcQuoteNormalization() {
        when(instrumentDimMapper.selectList(any())).thenReturn(List.of(
                InstrumentDim.builder()
                        .exchange("binance")
                        .sourceSymbol("ETHBTC")
                        .stdSymbol("ETH-BTC")
                        .baseCurrency("ETH")
                        .quoteCurrency("BTC")
                        .status(1)
                        .build(),
                InstrumentDim.builder()
                        .exchange("bybit")
                        .sourceSymbol("ETHBTC")
                        .stdSymbol("ETH-BTC")
                        .baseCurrency("ETH")
                        .quoteCurrency("BTC")
                        .status(1)
                        .build()));
        when(symbolConfigMapper.selectOne(any())).thenReturn(null);

        SymbolConfigService.SymbolValidationResult result = symbolConfigService
                .validateCandidateSymbol("ethbtc", "BTC");
        Assertions.assertTrue(result.valid());
        Assertions.assertEquals("ETH-BTC", result.symbol());
        Assertions.assertEquals("BTC", result.quoteCurrency());
        Assertions.assertEquals(2, result.exchangeCount());
    }
}
