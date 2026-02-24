package com.crypto.collector.client;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.crypto.common.entity.TradeEvent;
import lombok.extern.slf4j.Slf4j;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;

import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Bybit WebSocket 客户端
 */
@Slf4j
public class BybitWebSocketClient extends WebSocketClient {

    private final List<String> symbols;
    private final Consumer<TradeEvent> messageHandler;

    public BybitWebSocketClient(URI serverUri, List<String> symbols, Consumer<TradeEvent> messageHandler) {
        super(serverUri);
        this.symbols = new ArrayList<>(symbols);
        this.messageHandler = messageHandler;
        this.setConnectionLostTimeout(60);
    }

    @Override
    public void onOpen(ServerHandshake handshakedata) {
        log.info("Bybit WebSocket connected: {}", getURI());
        for (String symbol : symbols) {
            JSONObject req = new JSONObject();
            req.put("op", "subscribe");
            req.put("args", List.of("publicTrade." + toRawSymbol(symbol)));
            send(req.toJSONString());
        }
    }

    @Override
    public void onMessage(String message) {
        if (message == null || message.isBlank()) {
            return;
        }
        try {
            JSONObject root = JSONObject.parseObject(message);
            if (root == null) {
                return;
            }
            JSONArray data = root.getJSONArray("data");
            if (data == null || data.isEmpty()) {
                return;
            }
            for (int i = 0; i < data.size(); i++) {
                JSONObject item = data.getJSONObject(i);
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
    }

    @Override
    public void onError(Exception ex) {
        log.error("Bybit WebSocket error: {}", ex.getMessage(), ex);
    }

    private TradeEvent convert(JSONObject item) {
        try {
            String symbol = normalizeSymbol(item.getString("s"));
            Long eventTime = item.getLong("T");
            String tradeId = item.getString("i");
            BigDecimal price = item.getBigDecimal("p");
            BigDecimal qty = item.getBigDecimal("v");
            String side = item.getString("S");
            long now = System.currentTimeMillis();

            TradeEvent event = new TradeEvent();
            event.setEventType("trade");
            event.setEventTime(eventTime);
            event.setTradeTime(eventTime);
            event.setSymbol(symbol);
            event.setSourceExchange("bybit");
            event.setSourceSymbol(item.getString("s"));
            event.setTradeId((long) (tradeId == null ? 0 : tradeId.hashCode()));
            event.setPrice(price);
            event.setQuantity(qty);
            event.setIsBuyerMaker("Sell".equalsIgnoreCase(side));
            if (eventTime != null) {
                event.setLatencyMs(Math.max(0L, now - eventTime));
            } else {
                event.setLatencyMs(0L);
            }
            event.setDqScore(new BigDecimal("1.0000"));
            return event;
        } catch (Exception ex) {
            return null;
        }
    }

    private String toRawSymbol(String symbol) {
        if (symbol == null) {
            return "";
        }
        return symbol.replace("-", "").toUpperCase();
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
