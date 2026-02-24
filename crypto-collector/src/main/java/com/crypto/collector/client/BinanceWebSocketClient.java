package com.crypto.collector.client;

import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.JsonUtil;
import lombok.extern.slf4j.Slf4j;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;

import java.net.URI;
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

    private final String symbol;
    private final Consumer<TradeEvent> messageHandler;

    public BinanceWebSocketClient(URI serverUri, String symbol, Consumer<TradeEvent> messageHandler) {
        super(serverUri);
        this.symbol = symbol;
        this.messageHandler = messageHandler;
        this.setConnectionLostTimeout(60);
    }

    @Override
    public void onOpen(ServerHandshake handshakedata) {
        log.info("WebSocket connected: {} - Status: {}", symbol, handshakedata.getHttpStatus());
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
                tradeEvent.setSymbol(normalizeSymbol(rawSymbol));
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
                if (tradeEvent.getDqScore() == null) {
                    tradeEvent.setDqScore(new java.math.BigDecimal("1.0000"));
                }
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
        // 重连统一由 DataCollectorService 监控线程执行，避免重复重连。
        if (remote) {
            log.info("Binance reconnect for {} will be handled by monitor thread", symbol);
        }
    }

    @Override
    public void onError(Exception ex) {
        log.error("WebSocket error for {}: {}", symbol, ex.getMessage(), ex);
    }

    public String getSymbol() {
        return symbol;
    }

    private String normalizeSymbol(String raw) {
        if (raw == null || raw.isBlank()) {
            return raw;
        }
        String upper = raw.toUpperCase();
        if (upper.contains("-")) {
            return upper;
        }
        if (upper.endsWith("USDT")) {
            return upper.replace("USDT", "-USDT");
        }
        if (upper.endsWith("BTC")) {
            return upper.replace("BTC", "-BTC");
        }
        if (upper.endsWith("ETH")) {
            return upper.replace("ETH", "-ETH");
        }
        return upper;
    }
}
