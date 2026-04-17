package com.crypto.collector.client;

import com.crypto.common.entity.TradeEvent;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class BinanceWebSocketClientTest {

    @Test
    void onMessageShouldParseCombinedStreamTradePayload() throws Exception {
        List<TradeEvent> received = new ArrayList<>();
        BinanceWebSocketClient client = new BinanceWebSocketClient(
                new URI("ws://localhost"),
                List.of("BTCUSDT", "ETHUSDT"),
                received::add);

        client.onMessage("""
                {
                  "stream":"btcusdt@trade",
                  "data":{
                    "e":"trade",
                    "E":1700000000000,
                    "s":"BTCUSDT",
                    "t":12345,
                    "p":"65000.1",
                    "q":"0.42",
                    "b":1,
                    "a":2,
                    "T":1700000000000,
                    "m":true
                  }
                }
                """);

        assertEquals(1, received.size());
        TradeEvent event = received.get(0);
        assertEquals("BTC-USDT", event.getSymbol());
        assertEquals("binance", event.getSourceExchange());
        assertEquals("BTCUSDT", event.getSourceSymbol());
        assertEquals(12345L, event.getTradeId());
        assertEquals("trade", event.getEventType());
        assertFalse(event.getLatencyMs() < 0);
    }
}
