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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

class BybitWebSocketClientNetworkTest {

    @Test
    void shouldSubscribeAndConsumeTradePayloadOverRealWebSocketConnection() throws Exception {
        RecordingBybitServer server = new RecordingBybitServer(false);
        server.start();
        waitForCondition(() -> server.getPort() > 0, Duration.ofSeconds(5), "WebSocket test server did not start");

        List<TradeEvent> received = new CopyOnWriteArrayList<>();
        CloseAwareBybitWebSocketClient client = new CloseAwareBybitWebSocketClient(
                new URI("ws://127.0.0.1:" + server.getPort()),
                List.of("BTC-USDT", "ETH-USDT"),
                received::add);

        try {
            Assertions.assertTrue(client.connectBlocking(5, TimeUnit.SECONDS));
            waitForCondition(() -> server.receivedMessages.size() >= 2, Duration.ofSeconds(5),
                    "Bybit client did not send subscribe messages");

            Assertions.assertTrue(server.receivedMessages.stream().anyMatch(message -> message.contains("publicTrade.BTCUSDT")));
            Assertions.assertTrue(server.receivedMessages.stream().anyMatch(message -> message.contains("publicTrade.ETHUSDT")));

            server.sendTrade("""
                    {
                      "topic":"publicTrade.BTCUSDT",
                      "data":[
                        {
                          "s":"BTCUSDT",
                          "T":1700000000000,
                          "i":"998877",
                          "p":"65000.10",
                          "v":"0.42",
                          "S":"Buy"
                        }
                      ]
                    }
                    """);

            waitForCondition(() -> received.size() == 1, Duration.ofSeconds(5),
                    "Bybit trade payload was not delivered to handler");

            TradeEvent event = received.get(0);
            Assertions.assertEquals("BTC-USDT", event.getSymbol());
            Assertions.assertEquals("bybit", event.getSourceExchange());
            Assertions.assertEquals("BTCUSDT", event.getSourceSymbol());
            Assertions.assertEquals(998877L, event.getTradeId());
            Assertions.assertEquals("trade", event.getEventType());

            server.closeCurrentConnection(1000, "server-close");
            Assertions.assertTrue(client.awaitClose(Duration.ofSeconds(5)),
                    "Bybit client did not observe remote close");
        } finally {
            try { client.close(); } catch (Exception ignore) { /* ignore */ }
            server.stop(1000);
        }
    }

    @Test
    void shouldBecomeClosedWhenServerClosesImmediatelyAfterOpen() throws Exception {
        RecordingBybitServer server = new RecordingBybitServer(true);
        server.start();
        waitForCondition(() -> server.getPort() > 0, Duration.ofSeconds(5), "WebSocket test server did not start");

        CloseAwareBybitWebSocketClient client = new CloseAwareBybitWebSocketClient(
                new URI("ws://127.0.0.1:" + server.getPort()),
                List.of("BTC-USDT"),
                event -> { });

        try {
            boolean connectedBeforeRemoteClose = client.connectBlocking(5, TimeUnit.SECONDS);
            waitForCondition(server::hasAcceptedConnection, Duration.ofSeconds(5),
                    "Bybit test server did not accept the close-on-open connection");
            waitForCondition(() -> client.isClosed() || !client.isOpen(), Duration.ofSeconds(5),
                    "Bybit client did not observe immediate remote close");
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

    private static final class CloseAwareBybitWebSocketClient extends BybitWebSocketClient {
        private final CountDownLatch closed = new CountDownLatch(1);

        private CloseAwareBybitWebSocketClient(URI serverUri, List<String> symbols, Consumer<TradeEvent> messageHandler) {
            super(serverUri, symbols, messageHandler);
        }

        @Override
        public void onClose(int code, String reason, boolean remote) {
            super.onClose(code, reason, remote);
            closed.countDown();
        }

        private boolean awaitClose(Duration timeout) throws InterruptedException {
            return closed.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
        }
    }

    private static final class RecordingBybitServer extends WebSocketServer {
        private final List<String> receivedMessages = new CopyOnWriteArrayList<>();
        private final boolean closeOnOpen;
        private volatile WebSocket connection;

        private RecordingBybitServer(boolean closeOnOpen) {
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
