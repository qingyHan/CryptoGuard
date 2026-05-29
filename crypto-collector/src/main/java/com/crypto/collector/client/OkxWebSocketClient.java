package com.crypto.collector.client;

import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.SymbolUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * OKX WebSocket 客户端
 * <p>
 * 负责与 OKX 交易所建立 WebSocket 长连接，订阅并解析实时交易数据。
 * 具备自动重连、心跳维持及异常处理机制。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
public class OkxWebSocketClient extends WebSocketClient {
    private static final long HEARTBEAT_INTERVAL_SECONDS = 20L;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final List<String> symbols;                // 交易对列表，如 BTC-USDT/ETH-USDT
    private final String connectionLabel;
    private final Consumer<TradeEvent> messageHandler;  // 消息处理回调
    // [H-C6] 使用全局共享心跳调度器，停止时只 cancel task，不再 shutdown executor。
    private volatile ScheduledFuture<?> heartbeatTask;

    public OkxWebSocketClient(URI serverUri, String symbol, Consumer<TradeEvent> messageHandler) {
        this(serverUri, List.of(symbol), messageHandler);
    }

    public OkxWebSocketClient(URI serverUri, List<String> symbols, Consumer<TradeEvent> messageHandler) {
        super(serverUri);
        this.symbols = new ArrayList<>(symbols == null ? List.of() : symbols);
        this.connectionLabel = this.symbols.isEmpty() ? "okx-stream" : String.join(",", this.symbols);
        this.messageHandler = messageHandler;
        this.setConnectionLostTimeout(60);  // 60秒超时
    }

    @Override
    public void onOpen(ServerHandshake handshakedata) {
        log.info("OKX WebSocket connected: {} - Status: {}", connectionLabel, handshakedata.getHttpStatus());
        startHeartbeat();

        // 订阅交易频道
        subscribeToTrades();
    }

    /**
     * 发送订阅请求
     * <p>
     * 连接建立后，向 OKX 发送 JSON 订阅指令。订阅频道为 {@code trades}。
     * 自动处理 Symbol 格式转换（如 BTCUSDT &rarr; BTC-USDT）。
     * </p>
     */
    private void subscribeToTrades() {
        try {
            ObjectNode request = MAPPER.createObjectNode();
            request.put("op", "subscribe");
            ArrayNode args = request.putArray("args");
            for (String symbol : symbols) {
                String instId = symbol.contains("-") ? symbol : SymbolUtils.normalizeSymbol(symbol);
                if (instId == null || instId.isBlank()) {
                    continue;
                }
                ObjectNode arg = args.addObject();
                arg.put("channel", "trades");
                arg.put("instId", instId);
            }
            if (args.isEmpty()) {
                return;
            }
            this.send(MAPPER.writeValueAsString(request));
            log.info("Subscribed to OKX trades for: {}", connectionLabel);
        } catch (Exception e) {
            log.error("Failed to subscribe to trades for {}: {}", connectionLabel, e.getMessage());
        }
    }

    @Override
    public void onMessage(String message) {
        if (message == null || message.isEmpty()) {
            return;
        }
        String payload = message.trim();
        if ("pong".equalsIgnoreCase(payload)) {
            return;
        }
        if ("ping".equalsIgnoreCase(payload)) {
            if (isOpen()) {
                this.send("pong");
            }
            return;
        }
        // 解析并处理消息
        try {
            JsonNode json = MAPPER.readTree(message);

            // 处理订阅响应
            if (json.has("event")) {
                String event = json.get("event").asText();
                if ("subscribe".equals(event)) {
                    log.info("Successfully subscribed: {}", json.has("arg") ? json.get("arg").toString() : "");
                } else if ("error".equals(event)) {
                    log.error("Subscription error: {}", json.has("msg") ? json.get("msg").asText() : "");
                }
                return;
            }

            // 处理交易数据
            if (json.has("data") && json.get("data").isArray()) {
                JsonNode dataArray = json.get("data");
                for (int i = 0; i < dataArray.size(); i++) {
                    JsonNode trade = dataArray.get(i);
                    TradeEvent tradeEvent = parseOkxTrade(trade);
                    if (tradeEvent != null && tradeEvent.isValid()) {
                        messageHandler.accept(tradeEvent);
                    }
                }
            }
        } catch (Exception e) {
            log.error("Error processing OKX message for {}: {}", connectionLabel, e.getMessage(), e);
        }
    }

    /**
     * 解析交易数据
     * <p>
     * 将 OKX 推送的原始 JSON 数据映射为系统内部的 {@link TradeEvent} 对象。
     * </p>
     * 
     * <h3>字段映射关系：</h3>
     * <ul>
     *   <li>{@code instId} &rarr; symbol</li>
     *   <li>{@code px} &rarr; price</li>
     *   <li>{@code sz} &rarr; quantity</li>
     *   <li>{@code ts} &rarr; tradeTime</li>
     *   <li>{@code side} &rarr; isBuyerMaker (buy=false, sell=true)</li>
     * </ul>
     */
    private TradeEvent parseOkxTrade(JsonNode trade) {
        // OKX 返回的交易数据格式：
        // {
        //   "instId": "BTC-USDT",    ← 交易对
        //   "tradeId": "123456",     ← 交易ID
        //   "px": "50000.5",         ← 价格 (Price)
        //   "sz": "0.01",            ← 数量 (Size)
        //   "side": "buy",           ← 买/卖方向
        //   "ts": "1234567890123"    ← 时间戳 (Timestamp)
        // }
    
        try {
            long tradeTs = Long.parseLong(trade.get("ts").asText());
            long now = Instant.now().toEpochMilli();
            String rawSymbol = trade.has("instId") ? trade.get("instId").asText() : null;
            TradeEvent event = new TradeEvent();
            event.setSymbol(SymbolUtils.normalizeSymbol(rawSymbol));
            event.setSourceExchange("okx");
            event.setSourceSymbol(rawSymbol);
            event.setTradeId(Long.parseLong(trade.get("tradeId").asText()));
            event.setPrice(new BigDecimal(trade.get("px").asText()));
            event.setQuantity(new BigDecimal(trade.get("sz").asText()));
            event.setTradeTime(tradeTs);
            event.setEventTime(tradeTs);
            // [H-C5] 同时记录链路延迟与有符号时钟漂移
            long skew = now - tradeTs;
            event.setLatencyMs(Math.max(0L, skew));
            event.setClockSkewMs(skew);
            // dqScore 由 TradeEventEnricher.computeDqScore 根据延迟等指标动态计算
            event.setEventType("trade");

            // OKX的side: buy/sell → isBuyerMaker
            String side = trade.has("side") ? trade.get("side").asText() : "";
            event.setIsBuyerMaker("sell".equals(side));

            return event;
        } catch (Exception e) {
            log.error("Failed to parse OKX trade: {}", trade, e);
            return null;
        }
    }

    @Override
    public void onClose(int code, String reason, boolean remote) {
        log.warn("OKX WebSocket closed: {} - Code: {}, Reason: {}, Remote: {}",
                connectionLabel, code, reason, remote);
        stopHeartbeat();
        // 重连由 DataCollectorService 统一调度，避免客户端级别重复重连风暴。
        if (remote) {
            log.info("OKX reconnect for {} will be handled by monitor thread", connectionLabel);
        }
    }

    @Override
    public void onError(Exception ex) {
        // [B2] 连接性错误降 WARN 不打堆栈；真实错误保留 ERROR+堆栈。
        if (WebSocketErrorClassifier.isConnectivityError(ex)) {
            log.warn("OKX WebSocket connectivity error for {}: {}", connectionLabel, ex.getMessage());
        } else {
            log.error("OKX WebSocket error for {}: {}", connectionLabel, ex.getMessage(), ex);
        }
    }

    private void startHeartbeat() {
        cancelHeartbeatTask();
        heartbeatTask = WebSocketHeartbeatExecutor.shared().scheduleAtFixedRate(() -> {
            if (!isOpen()) {
                return;
            }
            try {
                send("ping");
            } catch (Exception e) {
                log.debug("Failed to send OKX heartbeat for {}: {}", connectionLabel, e.getMessage());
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
        // [H-C6] 共享 executor，仅 cancel 本实例任务，不再 shutdown 全局池
        cancelHeartbeatTask();
    }

    public String getSymbol() {
        return connectionLabel;
    }

    public List<String> getSymbols() {
        return List.copyOf(symbols);
    }
}
