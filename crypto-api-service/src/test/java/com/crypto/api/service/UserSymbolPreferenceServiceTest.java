package com.crypto.api.service;

import com.crypto.api.entity.SymbolConfig;
import com.crypto.api.entity.UserSymbolPreference;
import com.crypto.api.repository.UserSymbolPreferenceMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UserSymbolPreferenceServiceTest {

    @Mock
    private UserSymbolPreferenceMapper userSymbolPreferenceMapper;

    @Mock
    private SymbolConfigService symbolConfigService;

    private UserSymbolPreferenceService service;

    @BeforeEach
    void setUp() {
        service = new UserSymbolPreferenceService(userSymbolPreferenceMapper, symbolConfigService);
    }

    @Test
    void replaceUserSymbolsShouldRejectInvalidSymbol() {
        when(symbolConfigService.getCollectableSymbols()).thenReturn(List.of(
                SymbolConfig.builder().symbol("BTC-USDT").build(),
                SymbolConfig.builder().symbol("ETH-USDT").build()));

        IllegalArgumentException ex = Assertions.assertThrows(IllegalArgumentException.class,
                () -> service.replaceUserSymbols(1L, 2L, List.of("DOGE-USDT")));
        Assertions.assertTrue(ex.getMessage().contains("无效交易对"));
    }

    @Test
    void replaceUserSymbolsShouldNormalizeAndPersistOrder() {
        when(symbolConfigService.getCollectableSymbols()).thenReturn(List.of(
                SymbolConfig.builder().symbol("BTC-USDT").build(),
                SymbolConfig.builder().symbol("ETH-USDT").build(),
                SymbolConfig.builder().symbol("SOL-USDT").build()));

        List<String> selected = service.replaceUserSymbols(1L, 2L, List.of("btcusdt", "ETH_USDT", "btcusdt"));
        Assertions.assertEquals(List.of("BTC-USDT", "ETH-USDT"), selected);

        ArgumentCaptor<UserSymbolPreference> captor = ArgumentCaptor.forClass(UserSymbolPreference.class);
        verify(userSymbolPreferenceMapper, times(2)).insert(captor.capture());
        List<UserSymbolPreference> inserted = captor.getAllValues();
        Assertions.assertEquals("BTC-USDT", inserted.get(0).getSymbol());
        Assertions.assertEquals(0, inserted.get(0).getSortOrder());
        Assertions.assertEquals("ETH-USDT", inserted.get(1).getSymbol());
        Assertions.assertEquals(1, inserted.get(1).getSortOrder());
    }

    @Test
    void replaceUserSymbolsShouldNormalizeBtcQuoteSymbol() {
        when(symbolConfigService.getCollectableSymbols()).thenReturn(List.of(
                SymbolConfig.builder().symbol("ETH-BTC").build(),
                SymbolConfig.builder().symbol("BTC-USDT").build()));
        when(symbolConfigService.getSupportedQuoteCurrencies(true)).thenReturn(List.of(
                Map.of("quoteCurrency", "USDT"),
                Map.of("quoteCurrency", "BTC"),
                Map.of("quoteCurrency", "ETH")));

        List<String> selected = service.replaceUserSymbols(1L, 2L, List.of("ethbtc"));
        Assertions.assertEquals(List.of("ETH-BTC"), selected);

        ArgumentCaptor<UserSymbolPreference> captor = ArgumentCaptor.forClass(UserSymbolPreference.class);
        verify(userSymbolPreferenceMapper).insert(captor.capture());
        Assertions.assertEquals("ETH-BTC", captor.getValue().getSymbol());
    }

    @Test
    void getUserSymbolPreferenceViewShouldUseDefaultPriorityWhenNoSavedRows() {
        when(symbolConfigService.getCollectableSymbols()).thenReturn(List.of(
                SymbolConfig.builder().symbol("BTC-USDT").displayName("Bitcoin").build(),
                SymbolConfig.builder().symbol("ETH-USDT").build(),
                SymbolConfig.builder().symbol("SOL-USDT").build()));
        when(userSymbolPreferenceMapper.selectList(any())).thenReturn(List.of());

        Map<String, Object> view = service.getUserSymbolPreferenceView(1L, 2L);
        @SuppressWarnings("unchecked")
        List<String> selected = (List<String>) view.get("selectedSymbols");
        Assertions.assertEquals(List.of("BTC-USDT", "ETH-USDT", "SOL-USDT"), selected);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> available = (List<Map<String, Object>>) view.get("availableSymbols");
        Assertions.assertEquals("Bitcoin", available.get(0).get("displayName"));
    }

    @Test
    void addCustomSymbolShouldAppendAtTail() {
        when(symbolConfigService.ensureCollectableSymbol("DOGEUSDT", "USDT")).thenReturn("DOGE-USDT");
        when(userSymbolPreferenceMapper.selectList(any())).thenReturn(List.of(
                UserSymbolPreference.builder().symbol("BTC-USDT").sortOrder(0).build(),
                UserSymbolPreference.builder().symbol("ETH-USDT").sortOrder(1).build()));

        Map<String, Object> result = service.addCustomSymbol(1L, 2L, "DOGEUSDT", "USDT");
        Assertions.assertEquals("DOGE-USDT", result.get("addedSymbol"));

        ArgumentCaptor<UserSymbolPreference> captor = ArgumentCaptor.forClass(UserSymbolPreference.class);
        verify(userSymbolPreferenceMapper).insert(captor.capture());
        Assertions.assertEquals("DOGE-USDT", captor.getValue().getSymbol());
        Assertions.assertEquals(2, captor.getValue().getSortOrder());
    }

    @Test
    void addCustomSymbolShouldRejectWhenSelectionLimitExceeded() {
        when(symbolConfigService.ensureCollectableSymbol("DOGEUSDT", "USDT")).thenReturn("DOGE-USDT");
        List<UserSymbolPreference> saved = IntStream.range(0, 20)
                .mapToObj(i -> UserSymbolPreference.builder().symbol("S" + i + "-USDT").sortOrder(i).build())
                .toList();
        when(userSymbolPreferenceMapper.selectList(any())).thenReturn(saved);

        IllegalArgumentException ex = Assertions.assertThrows(IllegalArgumentException.class,
                () -> service.addCustomSymbol(1L, 2L, "DOGEUSDT", "USDT"));
        Assertions.assertTrue(ex.getMessage().contains("最多可选择"));
    }
}
