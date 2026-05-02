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

class OkxWebSocketClientNetworkTest {

    @Test
    void shouldSubscribeAndConsumeTradePayloadOverRealWebSocketConnection() throws Exception {
        RecordingOkxServer server = new RecordingOkxServer(false);
        server.start();
        waitForCondition(() -> server.getPort() > 0, Duration.ofSeconds(5), "WebSocket test server did not start");

        List<TradeEvent> received = new CopyOnWriteArrayList<>();
        OkxWebSocketClient client = new OkxWebSocketClient(
                new URI("ws://127.0.0.1:" + server.getPort() + "/ws/v5/public"),
                List.of("BTC-USDT", "ETH-USDT"),
                received::add);

        try {
            Assertions.assertTrue(client.connectBlocking(5, TimeUnit.SECONDS));
            waitForCondition(() -> !server.receivedMessages.isEmpty(), Duration.ofSeconds(5),
                    "OKX client did not send subscribe message");

            String subscribeMessage = server.receivedMessages.get(0);
            Assertions.assertTrue(subscribeMessage.contains("\"channel\":\"trades\""));
            Assertions.assertTrue(subscribeMessage.contains("\"instId\":\"BTC-USDT\""));
            Assertions.assertTrue(subscribeMessage.contains("\"instId\":\"ETH-USDT\""));

            server.sendTrade("""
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

            waitForCondition(() -> received.size() == 1, Duration.ofSeconds(5),
                    "OKX trade payload was not delivered to handler");

            TradeEvent event = received.get(0);
            Assertions.assertEquals("BTC-USDT", event.getSymbol());
            Assertions.assertEquals("okx", event.getSourceExchange());
            Assertions.assertEquals("BTC-USDT", event.getSourceSymbol());
            Assertions.assertEquals(778899L, event.getTradeId());
            Assertions.assertEquals("trade", event.getEventType());

            server.closeCurrentConnection(1000, "server-close");
            waitForCondition(client::isClosed, Duration.ofSeconds(5),
                    "OKX client did not transition to CLOSED after remote close");
        } finally {
            try { client.close(); } catch (Exception ignore) { /* ignore */ }
            server.stop(1000);
        }
    }

    @Test
    void shouldBecomeClosedWhenServerClosesImmediatelyAfterOpen() throws Exception {
        RecordingOkxServer server = new RecordingOkxServer(true);
        server.start();
        waitForCondition(() -> server.getPort() > 0, Duration.ofSeconds(5), "WebSocket test server did not start");

        OkxWebSocketClient client = new OkxWebSocketClient(
                new URI("ws://127.0.0.1:" + server.getPort() + "/ws/v5/public"),
                List.of("BTC-USDT"),
                event -> { });

        try {
            boolean connectedBeforeRemoteClose = client.connectBlocking(5, TimeUnit.SECONDS);
            waitForCondition(server::hasAcceptedConnection, Duration.ofSeconds(5),
                    "OKX test server did not accept the close-on-open connection");
            waitForCondition(() -> client.isClosed() || !client.isOpen(), Duration.ofSeconds(5),
                    "OKX client did not observe immediate remote close");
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

    private static final class RecordingOkxServer extends WebSocketServer {
        private final List<String> receivedMessages = new CopyOnWriteArrayList<>();
        private final boolean closeOnOpen;
        private volatile WebSocket connection;

        private RecordingOkxServer(boolean closeOnOpen) {
            super(new InetSocketAddress("127.0.0.1", 0));
            this.closeOnOpen = closeOnOpen;
        }

        @Override
        public void onOpen(WebSocket conn, ClientHandshake handshake) {
            this.connection = conn;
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
            receivedMessages.add(message);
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
