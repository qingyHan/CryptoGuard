package com.crypto.api.listener;

import com.crypto.api.service.MarketDataService;
import com.crypto.api.websocket.WebSocketPushService;
import com.crypto.common.market.QuoteAvailability;
import com.crypto.common.utils.JsonUtil;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.lang.NonNull;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Redis消息监听器
 * <p>
 * 监听Redis发布的消息并通过WebSocket推送给前端
 */
@Slf4j
@Component
public class RedisMessageListener implements MessageListener {

    private final RedisMessageListenerContainer listenerContainer;
    private final WebSocketPushService webSocketPushService;
    private final MarketDataService marketDataService;

    // Redis频道名称常量
    private static final String PRICE_CHANNEL = "crypto:price";

    /**
     * 构造函数
     * @param listenerContainer 订阅Redis频道容器
     * @param webSocketPushService WebSocket推送服务
     * @param marketDataService 行情读服务，接收报价变化后失效进程缓存
     */
    public RedisMessageListener(
            RedisMessageListenerContainer listenerContainer,
            WebSocketPushService webSocketPushService, MarketDataService marketDataService) {
        this.listenerContainer = listenerContainer;
        this.webSocketPushService = webSocketPushService;
        this.marketDataService = marketDataService;
    }

    /**
     * 初始化后订阅Redis频道
     */
    @PostConstruct
    public void init() {
        // 告警必须先经 Kafka 摄取、持久化和权限归属，再推送；Redis 只承载实时价格。
        // 订阅价格更新频道
        listenerContainer.addMessageListener(this, new ChannelTopic(PRICE_CHANNEL));

        log.info("Redis消息监听器初始化完成，已订阅频道: {}", PRICE_CHANNEL);
    }

    /**
     * 接收Redis消息并转发到WebSocket
     */
    @Override
    public void onMessage(@NonNull Message message, @Nullable byte[] pattern) {
        try {
            String channel = new String(message.getChannel(), StandardCharsets.UTF_8);
            String body = new String(message.getBody(), StandardCharsets.UTF_8);

            log.debug("收到Redis消息，频道: {}", channel);

            switch (channel) {
                case PRICE_CHANNEL:
                    handlePriceMessage(body);
                    break;
                default:
                    log.warn("收到未知频道的消息: {}", channel);
            }

        } catch (Exception e) {
            log.error("处理Redis消息失败: {}", e.getMessage(), e);
        }
    }

    /**
     * 处理价格更新消息
     */
    private void handlePriceMessage(String message) {
        try {
            Map<String, Object> priceData = JsonUtil.fromJsonToMap(message);

            if (priceData != null && priceData.containsKey("symbol")) {
                String symbol = (String) priceData.get("symbol");

                marketDataService.onRealtimeQuoteChanged(symbol, QuoteAvailability.fromWire(priceData.get("availability")));

                // 推送到对应交易对的价格主题
                webSocketPushService.pushPriceUpdate(symbol, priceData);

                log.trace("价格更新已转发到WebSocket: {}", symbol);
            }
        } catch (Exception e) {
            log.error("处理价格更新消息失败: {}", e.getMessage(), e);
        }
    }
}
