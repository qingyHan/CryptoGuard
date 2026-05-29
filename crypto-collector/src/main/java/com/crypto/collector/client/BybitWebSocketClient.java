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
    // [H-C6] 使用全局共享心跳调度器
    private volatile ScheduledFuture<?> heartbeatTask;

    public BybitWebSocketClient(URI serverUri, List<String> symbols, Consumer<TradeEvent> messageHandler) {
        super(serverUri);
        this.symbols = new ArrayList<>(symbols);
        this.messageHandler = messageHandler;
        this.setConnectionLostTimeout(60);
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
        // [H-C7] 通过状态钩子主动通知监控线程立即触发重连（避免 monitor 2 分钟阈值）。
        // 若 onCloseHandler 未注入则保持现状由 monitor 周期检查。
        Runnable handler = this.onCloseHandler;
        if (remote && handler != null) {
            try {
                handler.run();
            } catch (Exception e) {
                log.debug("Bybit onCloseHandler invocation failed: {}", e.getMessage());
            }
        }
    }

    /** [H-C7] 由 DataCollectorService 注入，用于在远端断连时立即触发 fast-reconnect。 */
    private volatile Runnable onCloseHandler;

    public void setOnCloseHandler(Runnable handler) {
        this.onCloseHandler = handler;
    }

    @Override
    public void onError(Exception ex) {
        // [B2] 连接性错误降 WARN 不打堆栈；真实错误保留 ERROR+堆栈。
        if (WebSocketErrorClassifier.isConnectivityError(ex)) {
            log.warn("Bybit WebSocket connectivity error: {}", ex.getMessage());
        } else {
            log.error("Bybit WebSocket error: {}", ex.getMessage(), ex);
        }
    }

    private void startHeartbeat() {
        cancelHeartbeatTask();
        heartbeatTask = WebSocketHeartbeatExecutor.shared().scheduleAtFixedRate(() -> {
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
        // [H-C6] 仅 cancel 本实例任务
        cancelHeartbeatTask();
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
                // [H-C5] 同时记录有符号时钟漂移，避免领先时钟被夹为 0
                long skew = now - eventTime;
                event.setLatencyMs(Math.max(0L, skew));
                event.setClockSkewMs(skew);
            } else {
                event.setLatencyMs(0L);
            }
            // dqScore 由 TradeEventEnricher.computeDqScore 根据延迟等指标动态计算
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
     * 解析 Bybit tradeId 字符串为 long（仅当原值为纯数字时）。
     * <p>
     * [L-C1] 原实现在非数字 tradeId 时返回 64-bit FNV hash 并放入同一字段，
     * 与下游"真实 tradeId 长整型"共用命名空间，存在低概率 hash 碰撞造成误去重。
     * 修复为：非数字直接返回 null（由 DWD/Collector 走 synthetic-key 路径），
     * 真正需要原始 id 时由调用方读取 {@code sourceTradeId} 字符串字段。
     * </p>
     */
    private static Long parseTradeId(String tradeId) {
        if (tradeId == null || tradeId.isEmpty()) {
            return null;
        }
        try {
            return Long.parseLong(tradeId);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
