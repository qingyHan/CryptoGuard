package com.crypto.collector.client;

import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.JsonUtil;
import com.crypto.common.utils.SymbolUtils;
import lombok.extern.slf4j.Slf4j;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;

import java.net.URI;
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

    private final String symbol;
    private final Consumer<TradeEvent> messageHandler;
    private final ScheduledExecutorService heartbeatExecutor;
    private volatile ScheduledFuture<?> heartbeatTask;

    public BinanceWebSocketClient(URI serverUri, String symbol, Consumer<TradeEvent> messageHandler) {
        super(serverUri);
        this.symbol = symbol;
        this.messageHandler = messageHandler;
        this.setConnectionLostTimeout(60);
        this.heartbeatExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "binance-heartbeat-" + symbol);
            t.setDaemon(true);
            return t;
        });
    }

    @Override
    public void onOpen(ServerHandshake handshakedata) {
        log.info("WebSocket connected: {} - Status: {}", symbol, handshakedata.getHttpStatus());
        startHeartbeat();
    }

    @Override
    public void onMessage(String message) {
        if (message == null || message.isEmpty()) {
            return;
        }

        try {
            // 解析交易事件
            TradeEvent tradeEvent = JsonUtil.fromJson(message, TradeEvent.class);

            if (tradeEvent != null) {
                String rawSymbol = tradeEvent.getSymbol();
                tradeEvent.setSymbol(SymbolUtils.normalizeSymbol(rawSymbol));
                tradeEvent.setSourceExchange("binance");
                tradeEvent.setSourceSymbol(rawSymbol);
                if (tradeEvent.getEventType() == null || tradeEvent.getEventType().isBlank()) {
                    tradeEvent.setEventType("trade");
                }
                if (tradeEvent.getTradeTime() == null && tradeEvent.getEventTime() != null) {
                    tradeEvent.setTradeTime(tradeEvent.getEventTime());
                }
                if (tradeEvent.getEventTime() == null && tradeEvent.getTradeTime() != null) {
                    tradeEvent.setEventTime(tradeEvent.getTradeTime());
                }
                if (tradeEvent.getTradeTime() != null) {
                    long now = System.currentTimeMillis();
                    tradeEvent.setLatencyMs(Math.max(0L, now - tradeEvent.getTradeTime()));
                }
                // dqScore由DataCollectorService.computeDqScore()根据延迟等指标动态计算
            }

            if (tradeEvent != null && tradeEvent.isValid()) {
                // 处理交易事件
                messageHandler.accept(tradeEvent);
            } else {
                log.warn("Invalid trade event received: {}", message);
            }
        } catch (Exception e) {
            log.error("Error processing message for {}: {}", symbol, e.getMessage(), e);
        }
    }

    @Override
    public void onClose(int code, String reason, boolean remote) {
        log.warn("WebSocket closed: {} - Code: {}, Reason: {}, Remote: {}",
                symbol, code, reason, remote);
        stopHeartbeat();
        // 重连统一由 DataCollectorService 监控线程执行，避免重复重连。
        if (remote) {
            log.info("Binance reconnect for {} will be handled by monitor thread", symbol);
        }
    }

    @Override
    public void onError(Exception ex) {
        log.error("WebSocket error for {}: {}", symbol, ex.getMessage(), ex);
    }

    private void startHeartbeat() {
        cancelHeartbeatTask();
        heartbeatTask = heartbeatExecutor.scheduleAtFixedRate(() -> {
            if (!isOpen()) return;
            try {
                sendPing();
            } catch (Exception e) {
                log.debug("Failed to send Binance heartbeat for {}: {}", symbol, e.getMessage());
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
        return symbol;
    }
}
