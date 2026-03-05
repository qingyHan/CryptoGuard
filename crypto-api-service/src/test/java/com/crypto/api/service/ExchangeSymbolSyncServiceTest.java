package com.crypto.api.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.crypto.api.entity.InstrumentDim;
import com.crypto.api.repository.InstrumentDimMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ExchangeSymbolSyncServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Mock
    private InstrumentDimMapper instrumentDimMapper;

    @Test
    void syncShouldMergeBinanceSymbolsAcrossRegionalEndpoints() {
        when(instrumentDimMapper.selectOne(any())).thenReturn(null);
        when(instrumentDimMapper.insert(any())).thenReturn(1);

        Map<String, ObjectNode> payloadByUrl = new LinkedHashMap<>();
        payloadByUrl.put("https://api.binance.us/api/v3/exchangeInfo", binancePayload(List.of(
                symbol("BTCUSDT", "BTC", "USDT", "TRADING"),
                symbol("ETHUSDT", "ETH", "USDT", "BREAK"))));
        payloadByUrl.put("https://data-api.binance.vision/api/v3/exchangeInfo", binancePayload(List.of(
                symbol("ETHUSDT", "ETH", "USDT", "TRADING"),
                symbol("SOLUSDT", "SOL", "USDT", "TRADING"))));

        ExchangeSymbolSyncService service = new StubExchangeSymbolSyncService(instrumentDimMapper, payloadByUrl);
        Map<String, Object> result = service.sync(
                new ExchangeSymbolSyncService.AdminSyncOptions(List.of("binance"), List.of("USDT"), 50));

        Assertions.assertEquals(3, ((Number) result.get("inserted")).intValue());
        Assertions.assertEquals(0, ((Number) result.get("invalid")).intValue());

        @SuppressWarnings("unchecked")
        Map<String, Object> detail = (Map<String, Object>) result.get("detail");
        @SuppressWarnings("unchecked")
        Map<String, Object> binanceDetail = (Map<String, Object>) detail.get("binance");
        Assertions.assertEquals(3, ((Number) binanceDetail.get("total")).intValue());

        ArgumentCaptor<InstrumentDim> captor = ArgumentCaptor.forClass(InstrumentDim.class);
        verify(instrumentDimMapper, times(3)).insert(captor.capture());

        List<InstrumentDim> inserts = captor.getAllValues();
        Map<String, InstrumentDim> bySourceSymbol = inserts.stream()
                .collect(Collectors.toMap(InstrumentDim::getSourceSymbol, item -> item));
        Assertions.assertTrue(bySourceSymbol.containsKey("BTCUSDT"));
        Assertions.assertTrue(bySourceSymbol.containsKey("ETHUSDT"));
        Assertions.assertTrue(bySourceSymbol.containsKey("SOLUSDT"));
        Assertions.assertEquals(1, bySourceSymbol.get("ETHUSDT").getStatus());
    }

    @Test
    void syncShouldReturnExchangeErrorWhenAllBinanceEndpointsFail() {
        Map<String, ObjectNode> payloadByUrl = Map.of();
        ExchangeSymbolSyncService service = new StubExchangeSymbolSyncService(instrumentDimMapper, payloadByUrl);

        Map<String, Object> result = service.sync(
                new ExchangeSymbolSyncService.AdminSyncOptions(List.of("binance"), null, 50));

        Assertions.assertEquals(0, ((Number) result.get("inserted")).intValue());
        @SuppressWarnings("unchecked")
        Map<String, Object> detail = (Map<String, Object>) result.get("detail");
        @SuppressWarnings("unchecked")
        Map<String, Object> binanceDetail = (Map<String, Object>) detail.get("binance");
        String error = String.valueOf(binanceDetail.get("error"));
        Assertions.assertTrue(error.contains("all Binance exchangeInfo endpoints failed"));
        verify(instrumentDimMapper, never()).insert(any());
    }

    private static ObjectNode symbol(String symbol, String baseAsset, String quoteAsset, String status) {
        ObjectNode row = MAPPER.createObjectNode();
        row.put("symbol", symbol);
        row.put("baseAsset", baseAsset);
        row.put("quoteAsset", quoteAsset);
        row.put("status", status);
        return row;
    }

    private static ObjectNode binancePayload(List<ObjectNode> rows) {
        ObjectNode json = MAPPER.createObjectNode();
        ArrayNode array = MAPPER.createArrayNode();
        rows.forEach(array::add);
        json.set("symbols", array);
        return json;
    }

    private static final class StubExchangeSymbolSyncService extends ExchangeSymbolSyncService {
        private final Map<String, ObjectNode> payloadByUrl;

        private StubExchangeSymbolSyncService(InstrumentDimMapper instrumentDimMapper, Map<String, ObjectNode> payloadByUrl) {
            super(instrumentDimMapper);
            this.payloadByUrl = payloadByUrl;
        }

        @Override
        protected JsonNode getJson(String url) {
            if ("https://api.binance.com/api/v3/exchangeInfo".equals(url)) {
                throw new IllegalStateException("http status 451");
            }
            ObjectNode payload = payloadByUrl.get(url);
            if (payload == null) {
                throw new IllegalStateException("endpoint unavailable");
            }
            return payload;
        }
    }
}
