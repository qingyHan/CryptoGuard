package com.crypto.collector.client;

import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.SymbolUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
 * Bybit WebSocket 客户端
 */
@Slf4j
public class BybitWebSocketClient extends WebSocketClient {

    private static final long HEARTBEAT_INTERVAL_SECONDS = 20L;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final List<String> symbols;
    private final Consumer<TradeEvent> messageHandler;
    private final ScheduledExecutorService heartbeatExecutor;
    private volatile ScheduledFuture<?> heartbeatTask;

    public BybitWebSocketClient(URI serverUri, List<String> symbols, Consumer<TradeEvent> messageHandler) {
        super(serverUri);
        this.symbols = new ArrayList<>(symbols);
        this.messageHandler = messageHandler;
        this.setConnectionLostTimeout(60);
        this.heartbeatExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "bybit-heartbeat");
            t.setDaemon(true);
            return t;
        });
    }

    @Override
    public void onOpen(ServerHandshake handshakedata) {
        log.info("Bybit WebSocket connected: {}", getURI());
        startHeartbeat();
        for (String symbol : symbols) {
            try {
                ObjectNode req = MAPPER.createObjectNode();
                req.put("op", "subscribe");
                req.putArray("args").add("publicTrade." + toRawSymbol(symbol));
                send(MAPPER.writeValueAsString(req));
            } catch (Exception e) {
                log.error("Failed to build subscribe message for {}: {}", symbol, e.getMessage());
            }
        }
    }

    @Override
    public void onMessage(String message) {
        if (message == null || message.isBlank()) {
            return;
        }
        try {
            JsonNode root = MAPPER.readTree(message);
            if (root == null) {
                return;
            }
            JsonNode data = root.get("data");
            if (data == null || !data.isArray() || data.isEmpty()) {
                return;
            }
            for (int i = 0; i < data.size(); i++) {
                JsonNode item = data.get(i);
                if (item == null) {
                    continue;
                }
                TradeEvent event = convert(item);
                if (event != null && event.isValid()) {
                    messageHandler.accept(event);
                }
            }
        } catch (Exception ex) {
            log.warn("Bybit message parse failed: {}", ex.getMessage());
        }
    }

    @Override
    public void onClose(int code, String reason, boolean remote) {
        log.warn("Bybit WebSocket closed: code={}, reason={}, remote={}", code, reason, remote);
        stopHeartbeat();
    }

    @Override
    public void onError(Exception ex) {
        log.error("Bybit WebSocket error: {}", ex.getMessage(), ex);
    }

    private void startHeartbeat() {
        cancelHeartbeatTask();
        heartbeatTask = heartbeatExecutor.scheduleAtFixedRate(() -> {
            if (!isOpen()) return;
            try {
                send("{\"op\":\"ping\"}");
            } catch (Exception e) {
                log.debug("Failed to send Bybit heartbeat: {}", e.getMessage());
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

    private TradeEvent convert(JsonNode item) {
        try {
            String symbol = SymbolUtils.normalizeSymbol(item.get("s").asText());
            JsonNode tNode = item.get("T");
            Long eventTime = tNode != null && !tNode.isNull() ? tNode.asLong() : null;
            String tradeId = item.has("i") ? item.get("i").asText() : null;
            BigDecimal price = item.has("p") ? new BigDecimal(item.get("p").asText()) : null;
            BigDecimal qty = item.has("v") ? new BigDecimal(item.get("v").asText()) : null;
            String side = item.has("S") ? item.get("S").asText() : "";
            long now = System.currentTimeMillis();

            TradeEvent event = new TradeEvent();
            event.setEventType("trade");
            event.setEventTime(eventTime);
            event.setTradeTime(eventTime);
            event.setSymbol(symbol);
            event.setSourceExchange("bybit");
            event.setSourceSymbol(item.has("s") ? item.get("s").asText() : symbol);
            event.setTradeId(parseTradeId(tradeId));
            event.setPrice(price);
            event.setQuantity(qty);
            event.setIsBuyerMaker("Sell".equalsIgnoreCase(side));
            if (eventTime != null) {
                event.setLatencyMs(Math.max(0L, now - eventTime));
            } else {
                event.setLatencyMs(0L);
            }
            // dqScore由DataCollectorService.computeDqScore()根据延迟等指标动态计算
            return event;
        } catch (Exception ex) {
            log.warn("Failed to convert Bybit trade item: {}", ex.getMessage());
            return null;
        }
    }

    private String toRawSymbol(String symbol) {
        if (symbol == null) {
            return "";
        }
        return symbol.replace("-", "").toUpperCase();
    }

    /**
     * 解析 Bybit tradeId 字符串为 long。
     * 优先使用 Long.parseLong；若格式非纯数字，则用 64-bit Murmur 风格散列以降低碰撞率。
     */
    private static long parseTradeId(String tradeId) {
        if (tradeId == null || tradeId.isEmpty()) {
            return 0L;
        }
        try {
            return Long.parseLong(tradeId);
        } catch (NumberFormatException e) {
            // 64-bit hash: combine upper/lower 32-bit halves with a large prime
            long h = 0xcbf29ce484222325L;
            for (int i = 0; i < tradeId.length(); i++) {
                h ^= tradeId.charAt(i);
                h *= 0x100000001b3L;
            }
            return h;
        }
    }
}
