package com.crypto.collector.client;

import com.crypto.common.entity.TradeEvent;
import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

class BinanceWebSocketClientNetworkTest {

    @Test
    void shouldConsumeCombinedStreamPayloadOverRealWebSocketConnection() throws Exception {
        RecordingBinanceServer server = new RecordingBinanceServer(false);
        server.start();
        waitForCondition(() -> server.getPort() > 0, Duration.ofSeconds(5), "WebSocket test server did not start");

        List<TradeEvent> received = new CopyOnWriteArrayList<>();
        BinanceWebSocketClient client = new BinanceWebSocketClient(
                new URI("ws://127.0.0.1:" + server.getPort() + "/stream?streams=btcusdt@trade/ethusdt@trade"),
                List.of("BTCUSDT", "ETHUSDT"),
                received::add);

        try {
            Assertions.assertTrue(client.connectBlocking(5, TimeUnit.SECONDS));
            waitForCondition(() -> server.resourceDescriptor != null, Duration.ofSeconds(5),
                    "Binance client did not complete websocket handshake");

            Assertions.assertTrue(server.resourceDescriptor.contains("btcusdt@trade/ethusdt@trade"));

            server.sendTrade("""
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

            waitForCondition(() -> received.size() == 1, Duration.ofSeconds(5),
                    "Binance trade payload was not delivered to handler");

            TradeEvent event = received.get(0);
            Assertions.assertEquals("BTC-USDT", event.getSymbol());
            Assertions.assertEquals("binance", event.getSourceExchange());
            Assertions.assertEquals("BTCUSDT", event.getSourceSymbol());
            Assertions.assertEquals(12345L, event.getTradeId());
            Assertions.assertEquals("trade", event.getEventType());

            server.closeCurrentConnection(1000, "server-close");
            waitForCondition(client::isClosed, Duration.ofSeconds(5),
                    "Binance client did not transition to CLOSED after remote close");
        } finally {
            try { client.close(); } catch (Exception ignore) { /* ignore */ }
            server.stop(1000);
        }
    }

    @Test
    void shouldBecomeClosedWhenServerClosesImmediatelyAfterOpen() throws Exception {
        RecordingBinanceServer server = new RecordingBinanceServer(true);
        server.start();
        waitForCondition(() -> server.getPort() > 0, Duration.ofSeconds(5), "WebSocket test server did not start");

        BinanceWebSocketClient client = new BinanceWebSocketClient(
                new URI("ws://127.0.0.1:" + server.getPort() + "/stream?streams=btcusdt@trade"),
                List.of("BTCUSDT"),
                event -> { });

        try {
            boolean connectedBeforeRemoteClose = client.connectBlocking(5, TimeUnit.SECONDS);
            waitForCondition(server::hasAcceptedConnection, Duration.ofSeconds(5),
                    "Binance test server did not accept the close-on-open connection");
            waitForCondition(() -> client.isClosed() || !client.isOpen(), Duration.ofSeconds(5),
                    "Binance client did not observe immediate remote close");
            Assertions.assertTrue(connectedBeforeRemoteClose || client.isClosed() || !client.isOpen());
        } finally {
            try { client.close(); } catch (Exception ignore) { /* ignore */ }
            server.stop(1000);
        }
    }

    private static void waitForCondition(BooleanSupplier condition, Duration timeout, String failureMessage)
            throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(25L);
        }
        Assertions.fail(failureMessage);
    }

    private static final class RecordingBinanceServer extends WebSocketServer {
        private final boolean closeOnOpen;
        private volatile WebSocket connection;
        private volatile String resourceDescriptor;

        private RecordingBinanceServer(boolean closeOnOpen) {
            super(new InetSocketAddress("127.0.0.1", 0));
            this.closeOnOpen = closeOnOpen;
        }

        @Override
        public void onOpen(WebSocket conn, ClientHandshake handshake) {
            this.connection = conn;
            this.resourceDescriptor = handshake.getResourceDescriptor();
            if (closeOnOpen) {
                conn.close(1000, "close-on-open");
            }
        }

        @Override
        public void onClose(WebSocket conn, int code, String reason, boolean remote) {
            // no-op
        }

        @Override
        public void onMessage(WebSocket conn, String message) {
            // Binance client does not send subscribe payloads after connect.
        }

        @Override
        public void onError(WebSocket conn, Exception ex) {
            // no-op
        }

        @Override
        public void onStart() {
            // no-op
        }

        private void sendTrade(String payload) {
            if (connection != null) {
                connection.send(payload);
            }
        }

        private void closeCurrentConnection(int code, String reason) {
            if (connection != null) {
                connection.close(code, reason);
            }
        }

        private boolean hasAcceptedConnection() {
            return connection != null;
        }
    }
}
