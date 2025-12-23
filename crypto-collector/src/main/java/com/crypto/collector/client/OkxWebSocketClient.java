package com.crypto.collector.client;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.crypto.common.entity.TradeEvent;
import lombok.extern.slf4j.Slf4j;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.util.function.Consumer;

/**
 * OKX WebSocket客户端 - 交易所数据源连接器
 * 
 * 本类负责与OKX交易所建立WebSocket连接，订阅实时交易数据流。
 * 
 * 主要功能：
 * - 建立和维护与OKX WebSocket服务器的长连接
 * - 订阅指定交易对的实时交易频道（trades channel）
 * - 解析OKX返回的JSON格式交易数据
 * - 将数据转换为系统标准的TradeEvent对象
 * - 通过回调函数将数据传递给DataCollectorService处理
 * - 处理连接异常和自动重连
 * 
 * OKX WebSocket协议说明：
 * - 连接地址：wss://ws.okx.com:8443/ws/v5/public
 * - 订阅格式：{"op":"subscribe","args":[{"channel":"trades","instId":"BTC-USDT"}]}
 * - 数据格式：{"arg":{"channel":"trades","instId":"BTC-USDT"},"data":[{"instId":"BTC-USDT","tradeId":"...","px":"92532.5","sz":"0.1",...}]}
 *
 * @author Crypto Analysis Platform
 * @since 1.0.0
 */
@Slf4j
public class OkxWebSocketClient extends WebSocketClient {

    private final String symbol;
    private final Consumer<TradeEvent> messageHandler;
    private volatile boolean isReconnecting = false;

    public OkxWebSocketClient(URI serverUri, String symbol, Consumer<TradeEvent> messageHandler) {
        super(serverUri);
        this.symbol = symbol;
        this.messageHandler = messageHandler;
        this.setConnectionLostTimeout(60);
    }

    @Override
    public void onOpen(ServerHandshake handshakedata) {
        log.info("OKX WebSocket connected: {} - Status: {}", symbol, handshakedata.getHttpStatus());
        isReconnecting = false;

        // 订阅交易频道
        subscribeToTrades();
    }

    /**
     * 订阅交易数据频道
     * 
     * 在WebSocket连接建立后，向OKX服务器发送订阅请求。
     * 订阅成功后，OKX会持续推送该交易对的所有实时成交数据。
     * 
     * 订阅消息格式：{"op":"subscribe","args":[{"channel":"trades","instId":"BTC-USDT"}]}
     * 
     * 注意：symbol格式需要转换（BTCUSDT → BTC-USDT）
     */
    private void subscribeToTrades() {
        try {
            // OKX订阅格式: {"op":"subscribe","args":[{"channel":"trades","instId":"BTC-USDT"}]}
            // 如果symbol已经包含连字符（如BTC-USDT），直接使用；否则转换（如BTCUSDT -> BTC-USDT）
            String instId = symbol.contains("-") ? symbol : symbol.replace("USDT", "-USDT");
            String subscribeMsg = String.format(
                "{\"op\":\"subscribe\",\"args\":[{\"channel\":\"trades\",\"instId\":\"%s\"}]}",
                instId
            );
            this.send(subscribeMsg);
            log.info("Subscribed to OKX trades for: {}", instId);
        } catch (Exception e) {
            log.error("Failed to subscribe to trades for {}: {}", symbol, e.getMessage());
        }
    }

    @Override
    public void onMessage(String message) {
        if (message == null || message.isEmpty()) {
            return;
        }

        try {
            JSONObject json = JSON.parseObject(message);

            // 处理订阅响应
            if (json.containsKey("event")) {
                String event = json.getString("event");
                if ("subscribe".equals(event)) {
                    log.info("Successfully subscribed: {}", json.getString("arg"));
                } else if ("error".equals(event)) {
                    log.error("Subscription error: {}", json.getString("msg"));
                }
                return;
            }

            // 处理交易数据
            if (json.containsKey("data")) {
                JSONArray dataArray = json.getJSONArray("data");
                for (int i = 0; i < dataArray.size(); i++) {
                    JSONObject trade = dataArray.getJSONObject(i);
                    TradeEvent tradeEvent = parseOkxTrade(trade);
                    if (tradeEvent != null && tradeEvent.isValid()) {
                        messageHandler.accept(tradeEvent);
                    }
                }
            }
        } catch (Exception e) {
            log.error("Error processing OKX message for {}: {}", symbol, e.getMessage(), e);
        }
    }

    /**
     * 解析OKX交易数据为TradeEvent
     */
    private TradeEvent parseOkxTrade(JSONObject trade) {
        try {
            // OKX交易数据格式:
            // {
            //   "instId": "BTC-USDT",
            //   "tradeId": "123456",
            //   "px": "50000.5",
            //   "sz": "0.01",
            //   "side": "buy",
            //   "ts": "1234567890123"
            // }

            TradeEvent event = new TradeEvent();
            event.setSymbol(symbol);
            event.setTradeId(Long.parseLong(trade.getString("tradeId")));
            event.setPrice(new BigDecimal(trade.getString("px")));
            event.setQuantity(new BigDecimal(trade.getString("sz")));
            event.setTradeTime(Long.parseLong(trade.getString("ts")));
            event.setEventTime(Instant.now().toEpochMilli());

            // OKX的side: buy/sell
            String side = trade.getString("side");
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
                symbol, code, reason, remote);

        // 非主动关闭时尝试重连
        if (remote && !isReconnecting) {
            scheduleReconnect();
        }
    }

    @Override
    public void onError(Exception ex) {
        log.error("OKX WebSocket error for {}: {}", symbol, ex.getMessage(), ex);
    }

    /**
     * 安排重连
     */
    private void scheduleReconnect() {
        if (isReconnecting) {
            return;
        }

        isReconnecting = true;
        log.info("Scheduling reconnect for {} in 5 seconds...", symbol);

        new Thread(() -> {
            try {
                Thread.sleep(5000);
                log.info("Attempting to reconnect: {}", symbol);
                this.reconnect();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.error("Reconnect interrupted for {}", symbol);
            } catch (Exception e) {
                log.error("Reconnect failed for {}: {}", symbol, e.getMessage());
                isReconnecting = false;
                // 如果重连失败,再次尝试
                scheduleReconnect();
            }
        }).start();
    }

    public String getSymbol() {
        return symbol;
    }
}
