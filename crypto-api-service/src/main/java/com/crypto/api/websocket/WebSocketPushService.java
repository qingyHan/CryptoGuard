package com.crypto.api.websocket;

import com.crypto.common.entity.AlertRecord;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * WebSocket推送服务 - 实时消息推送中心
 * 
 * 本服务负责通过WebSocket协议向前端推送实时数据，实现前端页面的实时更新。
 * 
 * 主要功能：
 * - 预警推送：实时推送新生成的预警到前端，用户无需刷新页面即可看到最新预警
 * - 市场统计推送：推送市场统计数据更新
 * - 价格更新推送：推送特定交易对的价格变化
 * - 系统消息广播：推送系统通知消息
 * - 用户消息推送：推送个人消息（点对点）
 * 
 * WebSocket主题说明：
 * - /topic/alerts：所有预警消息（广播）
 * - /topic/alerts/{symbol}：特定交易对的预警（如：/topic/alerts/BTCUSDT）
 * - /topic/market-stats：市场统计数据
 * - /topic/price/{symbol}：特定交易对的价格更新
 * - /topic/system：系统消息
 * - /user/{username}/queue/notifications：用户个人消息队列
 * 
 * 前端订阅示例：使用Stomp.js订阅预警主题，如 stompClient.subscribe('/topic/alerts', function(message) {...})
 * 
 * 数据流向：KafkaConsumerService收到预警 → WebSocketPushService.pushAlert() → 
 * Spring WebSocket (SimpMessagingTemplate) → 所有订阅/topic/alerts的前端客户端
 * 
 * 技术实现：
 * - 基于Spring WebSocket和STOMP协议
 * - 使用SimpMessagingTemplate进行消息发送
 * - 支持主题订阅（Topic）和队列订阅（Queue）
 * - 自动序列化为JSON格式发送
 *
 * @author Crypto Analysis Platform
 * @since 1.0.0
 */
@Slf4j
@Service
public class WebSocketPushService {

    private final SimpMessagingTemplate messagingTemplate;

    public WebSocketPushService(SimpMessagingTemplate messagingTemplate) {
        this.messagingTemplate = messagingTemplate;
    }

    /**
     * 推送预警消息到所有订阅的客户端
     * <p>
     * 客户端需要订阅 /topic/alerts 主题
     *
     * @param alertRecord 预警记录
     */
    public void pushAlert(AlertRecord alertRecord) {
        if (alertRecord == null) {
            log.warn("Attempted to push null alert record");
            return;
        }
        try {
            messagingTemplate.convertAndSend("/topic/alerts", alertRecord);

            log.debug("Pushed alert to WebSocket: id={}, symbol={}, type={}",
                    alertRecord.getId(), alertRecord.getSymbol(), alertRecord.getAlertType());

        } catch (Exception e) {
            log.error("Failed to push alert via WebSocket: {}", e.getMessage(), e);
        }
    }

    /**
     * 推送预警消息到指定交易对的主题
     * <p>
     * 客户端需要订阅 /topic/alerts/{symbol} 主题
     *
     * @param symbol      交易对符号
     * @param alertRecord 预警记录
     */
    public void pushAlertToSymbol(String symbol, AlertRecord alertRecord) {
        if (symbol == null || symbol.isBlank() || alertRecord == null) {
            log.warn("Invalid parameters for pushAlertToSymbol: symbol={}", symbol);
            return;
        }
        try {
            String destination = "/topic/alerts/" + symbol;
            messagingTemplate.convertAndSend(destination, alertRecord);

            log.debug("Pushed alert to WebSocket topic {}: id={}",
                    destination, alertRecord.getId());

        } catch (Exception e) {
            log.error("Failed to push alert to symbol topic: {}", e.getMessage(), e);
        }
    }

    /**
     * 推送市场统计数据
     * <p>
     * 客户端需要订阅 /topic/market-stats 主题
     *
     * @param statistics 市场统计数据
     */
    public void pushMarketStats(Map<String, Object> statistics) {
        if (statistics == null || statistics.isEmpty()) {
            log.warn("Attempted to push null or empty statistics");
            return;
        }
        try {
            messagingTemplate.convertAndSend("/topic/market-stats", statistics);

            log.debug("Pushed market statistics to WebSocket");

        } catch (Exception e) {
            log.error("Failed to push market stats via WebSocket: {}", e.getMessage(), e);
        }
    }

    /**
     * 推送价格更新到指定交易对
     * <p>
     * 客户端需要订阅 /topic/price/{symbol} 主题
     *
     * @param symbol    交易对符号
     * @param priceData 价格数据
     */
    public void pushPriceUpdate(String symbol, Object priceData) {
        if (symbol == null || symbol.isBlank() || priceData == null) {
            return;
        }
        try {
            String destination = "/topic/price/" + symbol;
            messagingTemplate.convertAndSend(destination, priceData);

            log.trace("Pushed price update to WebSocket topic: {}", destination);

        } catch (Exception e) {
            log.error("Failed to push price update: {}", e.getMessage(), e);
        }
    }

    /**
     * 推送消息到指定用户
     * <p>
     * 客户端需要订阅 /user/queue/notifications 队列
     *
     * @param username 用户名
     * @param message  消息内容
     */
    public void pushToUser(String username, Object message) {
        if (username == null || username.isBlank() || message == null) {
            log.warn("Invalid parameters for pushToUser: username={}", username);
            return;
        }
        try {
            messagingTemplate.convertAndSendToUser(username, "/queue/notifications", message);

            log.debug("Pushed message to user {}", username);

        } catch (Exception e) {
            log.error("Failed to push message to user: {}", e.getMessage(), e);
        }
    }

    /**
     * 广播系统消息
     * <p>
     * 客户端需要订阅 /topic/system 主题
     *
     * @param message 系统消息
     */
    public void broadcastSystemMessage(Object message) {
        if (message == null) {
            log.warn("Attempted to broadcast null system message");
            return;
        }
        try {
            messagingTemplate.convertAndSend("/topic/system", message);

            log.info("Broadcasted system message");

        } catch (Exception e) {
            log.error("Failed to broadcast system message: {}", e.getMessage(), e);
        }
    }
}
