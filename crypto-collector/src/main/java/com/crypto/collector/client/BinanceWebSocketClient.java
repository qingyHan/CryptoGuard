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
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Binance WebSocket客户端
 * 连接Binance交易所实时交易流
 */
@Slf4j
public class BinanceWebSocketClient extends WebSocketClient {

    private static final long HEARTBEAT_INTERVAL_SECONDS = 30L;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final List<String> symbols;
    private final String connectionLabel;
    private final String sourceExchange;
    private final Consumer<TradeEvent> messageHandler;
    // 使用全局共享心跳调度器
    private volatile ScheduledFuture<?> heartbeatTask;

    public BinanceWebSocketClient(URI serverUri, String symbol, Consumer<TradeEvent> messageHandler) {
        this(serverUri, List.of(symbol), messageHandler);
    }

    public BinanceWebSocketClient(URI serverUri, List<String> symbols, Consumer<TradeEvent> messageHandler) {
        super(serverUri);
        this.symbols = new ArrayList<>(symbols == null ? List.of() : symbols);
        this.connectionLabel = this.symbols.isEmpty() ? "binance-stream" : String.join(",", this.symbols);
        this.sourceExchange = sourceExchange(serverUri);
        this.messageHandler = messageHandler;
        this.setConnectionLostTimeout(60);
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
        // 远端关闭是连接性事件（dev 无外网时高频发生），降 DEBUG；
        // 仅本地异常关闭（remote=false，可能是本地 bug）才 WARN。
        if (remote) {
            log.debug("WebSocket closed (remote): {} - Code: {}, Reason: {}", connectionLabel, code, reason);
        } else {
            log.warn("WebSocket closed (local): {} - Code: {}, Reason: {}", connectionLabel, code, reason);
        }
        stopHeartbeat();
        // 重连统一由 DataCollectorService 监控线程执行，避免重复重连。
    }

    @Override
    public void onError(Exception ex) {
        // 连接性错误（交易所不可达的预期情况）降 WARN 不打堆栈；真实错误保留 ERROR+堆栈。
        if (WebSocketErrorClassifier.isConnectivityError(ex)) {
            log.warn("WebSocket connectivity error for {}: {}", connectionLabel, ex.getMessage());
        } else {
            log.error("WebSocket error for {}: {}", connectionLabel, ex.getMessage(), ex);
        }
    }

    private void startHeartbeat() {
        cancelHeartbeatTask();
        heartbeatTask = WebSocketHeartbeatExecutor.shared().scheduleAtFixedRate(() -> {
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
        // 仅 cancel 本实例任务
        cancelHeartbeatTask();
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
        tradeEvent.setSourceExchange(sourceExchange);
        tradeEvent.setSourceSymbol(rawSymbol);
        tradeEvent.setTradeId(longValue(payload, "t"));
        tradeEvent.setPrice(decimalValue(payload, "p"));
        tradeEvent.setQuantity(decimalValue(payload, "q"));
        tradeEvent.setBuyerOrderId(longValue(payload, "b"));
        tradeEvent.setSellerOrderId(longValue(payload, "a"));
        tradeEvent.setIsBuyerMaker(booleanValue(payload, "m"));
        if (tradeEvent.getTradeTime() != null) {
            // 同时记录链路延迟（latencyMs >= 0）与有符号时钟漂移（clockSkewMs）。
            long skew = now - tradeEvent.getTradeTime();
            tradeEvent.setLatencyMs(Math.max(0L, skew));
            tradeEvent.setClockSkewMs(skew);
        }
        return tradeEvent;
    }

    private static String sourceExchange(URI serverUri) {
        String host = serverUri == null ? "" : serverUri.getHost();
        if (host != null && (host.equalsIgnoreCase("binance.us") || host.endsWith(".binance.us"))) {
            return "binance_us";
        }
        return "binance";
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
