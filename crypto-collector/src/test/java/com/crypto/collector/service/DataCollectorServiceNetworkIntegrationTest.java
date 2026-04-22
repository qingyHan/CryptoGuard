package com.crypto.collector.service;

import com.crypto.collector.config.BinanceProperties;
import com.crypto.collector.config.BybitProperties;
import com.crypto.collector.config.OkxApiProperties;
import com.crypto.common.entity.TradeEvent;
import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.argThat;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings({"rawtypes", "unchecked"})
class DataCollectorServiceNetworkIntegrationTest {

    @Mock
    private BinanceEndpointManager binanceEndpointManager;

    @Mock
    private SourceHealthService sourceHealthService;

    @Mock
    private SymbolMappingClient symbolMappingClient;

    @Mock
    private TradeEventProcessor tradeEventProcessor;

    @Mock
    private RedisTemplate<String, Object> redisTemplate;

    @Test
    void connectToBinanceGroupShouldFailOverToHealthyRealEndpointAndProcessTrade() throws Exception {
        RecordingBinanceServer blockedServer = new RecordingBinanceServer(true);
        RecordingBinanceServer healthyServer = new RecordingBinanceServer(false);
        blockedServer.start();
        healthyServer.start();
        waitForCondition(() -> blockedServer.getPort() > 0 && healthyServer.getPort() > 0,
                Duration.ofSeconds(5), "Binance test servers did not start");

        DataCollectorService service = createService("ws://127.0.0.1:1", true, 2, 2);
        try {
            String blockedEndpoint = websocketBaseUrl(blockedServer);
            String healthyEndpoint = websocketBaseUrl(healthyServer);

            when(binanceEndpointManager.buildEndpointCandidatesForSymbol("btcusdt"))
                    .thenReturn(List.of(blockedEndpoint, healthyEndpoint));
            when(binanceEndpointManager.isEndpointAllowedForSymbol(anyString(), anyString())).thenReturn(true);
            when(binanceEndpointManager.buildWsUrl(eq(blockedEndpoint), eq(List.of("btcusdt", "ethusdt"))))
                    .thenReturn(blockedEndpoint + "/stream?streams=btcusdt@trade/ethusdt@trade");
            when(binanceEndpointManager.buildWsUrl(eq(healthyEndpoint), eq(List.of("btcusdt", "ethusdt"))))
                    .thenReturn(healthyEndpoint + "/stream?streams=btcusdt@trade/ethusdt@trade");

            ReflectionTestUtils.invokeMethod(service, "connectToBinanceGroup", List.of("BTC-USDT", "ETH-USDT"));

            waitForCondition(() -> blockedServer.connectionCount.get() >= 1 && healthyServer.connectionCount.get() >= 1,
                    Duration.ofSeconds(5), "Binance failover did not attempt both endpoints");
            waitForCondition(() -> healthyServer.resourceDescriptor != null,
                    Duration.ofSeconds(5), "Healthy Binance endpoint did not receive websocket handshake");

            Assertions.assertTrue(healthyServer.resourceDescriptor.contains("btcusdt@trade/ethusdt@trade"));

            healthyServer.sendTrade("""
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

            verify(tradeEventProcessor, timeout(5000)).process(argThat(event ->
                    event instanceof TradeEvent tradeEvent
                            && "BTC-USDT".equals(tradeEvent.getSymbol())
                            && "binance".equals(tradeEvent.getSourceExchange())
                            && Long.valueOf(12345L).equals(tradeEvent.getTradeId())));
            verify(binanceEndpointManager).markEndpointFailure(eq("btcusdt"), eq(blockedEndpoint), org.mockito.ArgumentMatchers.any());
            verify(binanceEndpointManager).markEndpointSuccess("btcusdt", healthyEndpoint);
            verify(binanceEndpointManager).markEndpointSuccess("ethusdt", healthyEndpoint);
        } finally {
            service.shutdown();
            blockedServer.stop(1000);
            healthyServer.stop(1000);
        }
    }

    @Test
    void rebuildOkxSubscriptionsShouldOpenOneRealConnectionPerGroupAndSendGroupedSubscriptions() throws Exception {
        RecordingOkxServer server = new RecordingOkxServer(false);
        server.start();
        waitForCondition(() -> server.getPort() > 0, Duration.ofSeconds(5), "OKX test server did not start");

        DataCollectorService service = createService(websocketBaseUrl(server) + "/ws/v5/public", false, 2, 2);
        try {
            ReflectionTestUtils.invokeMethod(service, "rebuildOkxSubscriptions",
                    List.of("BTC-USDT", "ETH-USDT", "SOL-USDT"));

            waitForCondition(() -> server.connectionCount.get() == 2 && server.totalMessages() >= 2,
                    Duration.ofSeconds(5), "OKX grouped subscriptions were not established");

            List<String> subscribeMessages = server.allMessages();
            Assertions.assertTrue(subscribeMessages.stream().anyMatch(message ->
                    message.contains("\"instId\":\"BTC-USDT\"") && message.contains("\"instId\":\"ETH-USDT\"")));
            Assertions.assertTrue(subscribeMessages.stream().anyMatch(message ->
                    message.contains("\"instId\":\"SOL-USDT\"")));

            server.sendTradeToSubscribedConnection("BTC-USDT", """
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
            server.sendTradeToSubscribedConnection("SOL-USDT", """
                    {
                      "arg":{"channel":"trades","instId":"SOL-USDT"},
                      "data":[
                        {
                          "instId":"SOL-USDT",
                          "tradeId":"889900",
                          "px":"120.5",
                          "sz":"3.01",
                          "side":"sell",
                          "ts":"1700000000100"
                        }
                      ]
                    }
                    """);

            verify(tradeEventProcessor, timeout(5000)).process(argThat(event ->
                    event instanceof TradeEvent tradeEvent
                            && "BTC-USDT".equals(tradeEvent.getSymbol())
                            && "okx".equals(tradeEvent.getSourceExchange())));
            verify(tradeEventProcessor, timeout(5000)).process(argThat(event ->
                    event instanceof TradeEvent tradeEvent
                            && "SOL-USDT".equals(tradeEvent.getSymbol())
                            && "okx".equals(tradeEvent.getSourceExchange())));
        } finally {
            service.shutdown();
            server.stop(1000);
        }
    }

    private DataCollectorService createService(String okxWsUrl, boolean binanceEnabled, int okxBatchSize, int binanceBatchSize) {
        OkxApiProperties okxApiProperties = new OkxApiProperties();
        okxApiProperties.setWsUrl(okxWsUrl);
        okxApiProperties.setSubscriptionBatchSize(okxBatchSize);

        BinanceProperties binanceProperties = new BinanceProperties();
        binanceProperties.setEnabled(binanceEnabled);
        binanceProperties.setConnectionBatchSize(binanceBatchSize);

        BybitProperties bybitProperties = new BybitProperties();
        bybitProperties.setEnabled(false);

        lenient().when(tradeEventProcessor.getMessageCount()).thenReturn(new AtomicLong());
        lenient().when(binanceEndpointManager.normalizeBinanceSubscriptionSymbol(anyString()))
                .thenAnswer(invocation -> {
                    String symbol = invocation.getArgument(0, String.class);
                    return symbol == null ? "" : symbol.trim().toLowerCase().replace("-", "");
                });
        lenient().when(binanceEndpointManager.resolveStdSymbol(anyString()))
                .thenAnswer(invocation -> {
                    String symbol = invocation.getArgument(0, String.class);
                    if (symbol == null) {
                        return null;
                    }
                    String normalized = symbol.trim().toUpperCase().replace("-", "");
                    if (normalized.endsWith("USDT") && normalized.length() > 4) {
                        return normalized.substring(0, normalized.length() - 4) + "-USDT";
                    }
                    return normalized;
                });
        lenient().when(binanceEndpointManager.isReconnectBackoffActive(anyString())).thenReturn(false);

        return new DataCollectorService(
                okxApiProperties,
                binanceProperties,
                bybitProperties,
                binanceEndpointManager,
                sourceHealthService,
                symbolMappingClient,
                tradeEventProcessor,
                redisTemplate,
                null,
                null,
                null,
                null,
                null);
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

    private static String websocketBaseUrl(WebSocketServer server) {
        return "ws://127.0.0.1:" + server.getPort();
    }

    private static final class RecordingBinanceServer extends WebSocketServer {
        private final boolean closeOnOpen;
        private final AtomicInteger connectionCount = new AtomicInteger();
        private volatile WebSocket connection;
        private volatile String resourceDescriptor;

        private RecordingBinanceServer(boolean closeOnOpen) {
            super(new InetSocketAddress("127.0.0.1", 0));
            this.closeOnOpen = closeOnOpen;
        }

        @Override
        public void onOpen(WebSocket conn, ClientHandshake handshake) {
            this.connectionCount.incrementAndGet();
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
    }

    private static final class RecordingOkxServer extends WebSocketServer {
        private final boolean closeOnOpen;
        private final AtomicInteger connectionCount = new AtomicInteger();
        private final Map<WebSocket, List<String>> messagesByConnection = new ConcurrentHashMap<>();

        private RecordingOkxServer(boolean closeOnOpen) {
            super(new InetSocketAddress("127.0.0.1", 0));
            this.closeOnOpen = closeOnOpen;
        }

        @Override
        public void onOpen(WebSocket conn, ClientHandshake handshake) {
            this.connectionCount.incrementAndGet();
            this.messagesByConnection.put(conn, new CopyOnWriteArrayList<>());
            if (closeOnOpen) {
                conn.close(1000, "close-on-open");
            }
        }

        @Override
        public void onClose(WebSocket conn, int code, String reason, boolean remote) {
            this.messagesByConnection.remove(conn);
        }

        @Override
        public void onMessage(WebSocket conn, String message) {
            messagesByConnection.computeIfAbsent(conn, key -> new CopyOnWriteArrayList<>()).add(message);
        }

        @Override
        public void onError(WebSocket conn, Exception ex) {
            // no-op
        }

        @Override
        public void onStart() {
            // no-op
        }

        private int totalMessages() {
            return messagesByConnection.values().stream().mapToInt(List::size).sum();
        }

        private List<String> allMessages() {
            return messagesByConnection.values().stream().flatMap(List::stream).toList();
        }

        private void sendTradeToSubscribedConnection(String symbol, String payload) {
            messagesByConnection.forEach((connection, messages) -> {
                boolean matched = messages.stream().anyMatch(message -> message.contains("\"instId\":\"" + symbol + "\""));
                if (matched) {
                    connection.send(payload);
                }
            });
        }
    }
}
