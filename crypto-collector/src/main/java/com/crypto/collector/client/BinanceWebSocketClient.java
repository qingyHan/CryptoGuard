package com.crypto.collector.client;

import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.SymbolUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;

import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Binance WebSocket客户端
 * 连接Binance交易所实时交易流
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
public class BinanceWebSocketClient extends WebSocketClient {

    private static final long HEARTBEAT_INTERVAL_SECONDS = 30L;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final List<String> symbols;
    private final String connectionLabel;
    private final Consumer<TradeEvent> messageHandler;
    private final ScheduledExecutorService heartbeatExecutor;
    private volatile ScheduledFuture<?> heartbeatTask;

    public BinanceWebSocketClient(URI serverUri, String symbol, Consumer<TradeEvent> messageHandler) {
        this(serverUri, List.of(symbol), messageHandler);
    }

    public BinanceWebSocketClient(URI serverUri, List<String> symbols, Consumer<TradeEvent> messageHandler) {
        super(serverUri);
        this.symbols = new ArrayList<>(symbols == null ? List.of() : symbols);
        this.connectionLabel = this.symbols.isEmpty() ? "binance-stream" : String.join(",", this.symbols);
        this.messageHandler = messageHandler;
        this.setConnectionLostTimeout(60);
        this.heartbeatExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "binance-heartbeat-" + connectionLabel.replace(",", "_"));
            t.setDaemon(true);
            return t;
        });
    }

    @Override
    public void onOpen(ServerHandshake handshakedata) {
        log.info("WebSocket connected: {} - Status: {}", connectionLabel, handshakedata.getHttpStatus());
        startHeartbeat();
    }

    @Override
    public void onMessage(String message) {
        if (message == null || message.isEmpty()) {
            return;
        }

        try {
            JsonNode root = MAPPER.readTree(message);
            if (root == null || root.isNull()) {
                return;
            }
            if (root.has("result")) {
                return;
            }
            JsonNode payload = root.has("data") ? root.get("data") : root;
            TradeEvent tradeEvent = parseTradeEvent(payload);
            if (tradeEvent != null && tradeEvent.isValid()) {
                messageHandler.accept(tradeEvent);
            } else {
                log.warn("Invalid trade event received: {}", message);
            }
        } catch (Exception e) {
            log.error("Error processing message for {}: {}", connectionLabel, e.getMessage(), e);
        }
    }

    @Override
    public void onClose(int code, String reason, boolean remote) {
        log.warn("WebSocket closed: {} - Code: {}, Reason: {}, Remote: {}",
                connectionLabel, code, reason, remote);
        stopHeartbeat();
        // 重连统一由 DataCollectorService 监控线程执行，避免重复重连。
        if (remote) {
            log.info("Binance reconnect for {} will be handled by monitor thread", connectionLabel);
        }
    }

    @Override
    public void onError(Exception ex) {
        log.error("WebSocket error for {}: {}", connectionLabel, ex.getMessage(), ex);
    }

    private void startHeartbeat() {
        cancelHeartbeatTask();
        heartbeatTask = heartbeatExecutor.scheduleAtFixedRate(() -> {
            if (!isOpen()) return;
            try {
                sendPing();
            } catch (Exception e) {
                log.debug("Failed to send Binance heartbeat for {}: {}", connectionLabel, e.getMessage());
            }
        }, HEARTBEAT_INTERVAL_SECONDS, HEARTBEAT_INTERVAL_SECONDS, TimeUnit.SECONDS);
    }

    private void cancelHeartbeatTask() {
        ScheduledFuture<?> task = heartbeatTask;
        if (task != null) {
            task.cancel(true);
            heartbeatTask = null;
        }
    }

    private void stopHeartbeat() {
        cancelHeartbeatTask();
        heartbeatExecutor.shutdownNow();
    }

    public String getSymbol() {
        return connectionLabel;
    }

    public List<String> getSymbols() {
        return List.copyOf(symbols);
    }

    private TradeEvent parseTradeEvent(JsonNode payload) {
        if (payload == null || payload.isNull()) {
            return null;
        }
        String rawSymbol = textValue(payload, "s");
        Long eventTime = longValue(payload, "E");
        Long tradeTime = longValue(payload, "T");
        long now = System.currentTimeMillis();

        TradeEvent tradeEvent = new TradeEvent();
        tradeEvent.setEventType(textValueOrDefault(payload, "e", "trade"));
        tradeEvent.setEventTime(eventTime);
        tradeEvent.setTradeTime(tradeTime != null ? tradeTime : eventTime);
        tradeEvent.setSymbol(SymbolUtils.normalizeSymbol(rawSymbol));
        tradeEvent.setSourceExchange("binance");
        tradeEvent.setSourceSymbol(rawSymbol);
        tradeEvent.setTradeId(longValue(payload, "t"));
        tradeEvent.setPrice(decimalValue(payload, "p"));
        tradeEvent.setQuantity(decimalValue(payload, "q"));
        tradeEvent.setBuyerOrderId(longValue(payload, "b"));
        tradeEvent.setSellerOrderId(longValue(payload, "a"));
        tradeEvent.setIsBuyerMaker(booleanValue(payload, "m"));
        if (tradeEvent.getTradeTime() != null) {
            tradeEvent.setLatencyMs(Math.max(0L, now - tradeEvent.getTradeTime()));
        }
        return tradeEvent;
    }

    private String textValue(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private String textValueOrDefault(JsonNode node, String field, String fallback) {
        String value = textValue(node, field);
        return value == null || value.isBlank() ? fallback : value;
    }

    private Long longValue(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asLong();
    }

    private Boolean booleanValue(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asBoolean();
    }

    private BigDecimal decimalValue(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        return new BigDecimal(value.asText());
    }
}
