package com.crypto.collector.client.spi;

import com.crypto.collector.client.BybitWebSocketClient;
import com.crypto.common.entity.TradeEvent;
import org.java_websocket.enums.ReadyState;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.List;
import java.util.function.Consumer;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BybitConnectorAdapterTest {

    @Test
    void connectShouldRejectClientThatClosesImmediatelyAfterHandshake() throws Exception {
        BybitWebSocketClient candidate = mock(BybitWebSocketClient.class);
        when(candidate.isOpen()).thenReturn(false);
        when(candidate.getReadyState()).thenReturn(ReadyState.CLOSING);

        BybitConnectorAdapter adapter = new BybitConnectorAdapter(new URI("ws://localhost"), List.of("BTC-USDT"), event -> { }) {
            @Override
            BybitWebSocketClient createClient(URI targetUri, List<String> targetSymbols, Consumer<TradeEvent> handler) {
                return candidate;
            }
        };

        Assertions.assertThrows(IllegalStateException.class, adapter::connect);

        verify(candidate).connectBlocking();
        verify(candidate).close();
        Assertions.assertFalse(adapter.isOpen());
    }

    @Test
    void connectShouldPublishClientOnlyAfterSuccessfulHandshake() throws Exception {
        BybitWebSocketClient candidate = mock(BybitWebSocketClient.class);
        when(candidate.isOpen()).thenReturn(true);

        BybitConnectorAdapter adapter = new BybitConnectorAdapter(new URI("ws://localhost"), List.of("BTC-USDT"), event -> { }) {
            @Override
            BybitWebSocketClient createClient(URI targetUri, List<String> targetSymbols, Consumer<TradeEvent> handler) {
                return candidate;
            }
        };

        adapter.connect();

        verify(candidate).connectBlocking();
        verify(candidate, never()).close();
        Assertions.assertTrue(adapter.isOpen());
        Assertions.assertEquals(List.of("BTC-USDT"), adapter.getSubscribedSymbols());
    }
}
