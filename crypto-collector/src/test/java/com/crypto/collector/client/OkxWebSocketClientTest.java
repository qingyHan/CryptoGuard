package com.crypto.collector.client;

import com.crypto.common.entity.TradeEvent;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class OkxWebSocketClientTest {

    @Test
    void onMessageShouldParseMultiSymbolTradePayload() throws Exception {
        List<TradeEvent> received = new ArrayList<>();
        OkxWebSocketClient client = new OkxWebSocketClient(
                new URI("ws://localhost"),
                List.of("BTC-USDT", "ETH-USDT"),
                received::add);

        client.onMessage("""
                {
                  "arg":{"channel":"trades","instId":"BTC-USDT"},
                  "data":[
                    {
                      "instId":"BTC-USDT",
                      "tradeId":"778899",
                      "px":"50000.5",
                      "sz":"0.01",
                      "side":"buy",
                      "ts":"1700000000000"
                    }
                  ]
                }
                """);

        assertEquals(1, received.size());
        TradeEvent event = received.get(0);
        assertEquals("BTC-USDT", event.getSymbol());
        assertEquals("okx", event.getSourceExchange());
        assertEquals("BTC-USDT", event.getSourceSymbol());
        assertEquals(778899L, event.getTradeId());
        assertEquals("trade", event.getEventType());
        assertFalse(event.getLatencyMs() < 0);
    }
}
