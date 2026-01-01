package com.crypto.api.websocket;

import com.crypto.common.entity.AlertRecord;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * WebSocket推送服务 - 实时消息推送中心
 * <p>
 * 本服务负责通过WebSocket协议向前端推送实时数据，实现前端页面的实时更新。
 * <p>
 * 主要功能：
 * <ul>
 * <li>预警推送：实时推送新生成的预警到前端，用户无需刷新页面即可看到最新预警</li>
 * <li>市场统计推送：推送市场统计数据更新</li>
 * <li>价格更新推送：推送特定交易对的价格变化</li>
 * <li>系统消息广播：推送系统通知消息</li>
 * <li>用户消息推送：推送个人消息（点对点）</li>
 * </ul>
 * <p>
 * WebSocket主题说明：
 * <ul>
 * <li>/topic/alerts：所有预警消息（广播）</li>
 * <li>/topic/alerts/{symbol}：特定交易对的预警（如：/topic/alerts/BTCUSDT）</li>
 * <li>/topic/market-stats：市场统计数据</li>
 * <li>/topic/price/{symbol}：特定交易对的价格更新</li>
 * <li>/topic/system：系统消息</li>
 * <li>/user/{username}/queue/notifications：用户个人消息队列</li>
 * </ul>
 * <p>
 * 数据流向：KafkaConsumerService收到预警 → WebSocketPushService.pushAlert() →
 * Spring WebSocket (SimpMessagingTemplate) → 所有订阅/topic/alerts的前端客户端
 * <p>
 * 技术实现：
 * <ul>
 * <li>基于Spring WebSocket和STOMP协议</li>
 * <li>使用SimpMessagingTemplate进行消息发送</li>
 * <li>支持主题订阅（Topic）和队列订阅（Queue）</li>
 * <li>自动序列化为JSON格式发送</li>
 * </ul>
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
     * 客户端需要订阅 /topic/alerts 主题才能接收消息。
     * 消息会自动序列化为JSON格式发送。
     *
     * @param alertRecord 预警记录对象，不能为null
     */
    public void pushAlert(AlertRecord alertRecord) {
        if (alertRecord == null) {
            log.warn("尝试推送空的预警记录");
            return;
        }
        try {
            messagingTemplate.convertAndSend("/topic/alerts", alertRecord);

            log.debug("推送预警到WebSocket：id={}，交易对={}，类型={}",
                    alertRecord.getId(), alertRecord.getSymbol(), alertRecord.getAlertType());

        } catch (Exception e) {
            log.error("通过WebSocket推送预警失败：{}", e.getMessage(), e);
        }
    }

    /**
     * 推送预警消息到指定交易对的主题
     * <p>
     * 客户端需要订阅 /topic/alerts/{symbol} 主题才能接收特定交易对的预警消息。
     * 例如：订阅 /topic/alerts/BTCUSDT 可以只接收BTCUSDT的预警。
     *
     * @param symbol      交易对符号，如"BTCUSDT"，不能为空
     * @param alertRecord 预警记录对象，不能为null
     */
    public void pushAlertToSymbol(String symbol, AlertRecord alertRecord) {
        if (symbol == null || symbol.isBlank() || alertRecord == null) {
            log.warn("pushAlertToSymbol参数无效：交易对={}", symbol);
            return;
        }
        try {
            String destination = "/topic/alerts/" + symbol;
            messagingTemplate.convertAndSend(destination, alertRecord);

            log.debug("推送预警到WebSocket主题{}：id={}",
                    destination, alertRecord.getId());

        } catch (Exception e) {
            log.error("推送预警到交易对主题失败：{}", e.getMessage(), e);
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
            log.warn("尝试推送空的统计数据");
            return;
        }
        try {
            messagingTemplate.convertAndSend("/topic/market-stats", statistics);

            log.debug("推送市场统计数据到WebSocket");

        } catch (Exception e) {
            log.error("通过WebSocket推送市场统计数据失败：{}", e.getMessage(), e);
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

            log.trace("推送价格更新到WebSocket主题：{}", destination);

        } catch (Exception e) {
            log.error("推送价格更新失败：{}", e.getMessage(), e);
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
            log.warn("pushToUser参数无效：用户名={}", username);
            return;
        }
        try {
            messagingTemplate.convertAndSendToUser(username, "/queue/notifications", message);

            log.debug("推送消息给用户：{}", username);

        } catch (Exception e) {
            log.error("推送消息给用户失败：{}", e.getMessage(), e);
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
            log.warn("尝试广播空的系统消息");
            return;
        }
        try {
            messagingTemplate.convertAndSend("/topic/system", message);

            log.info("广播系统消息");

        } catch (Exception e) {
            log.error("广播系统消息失败：{}", e.getMessage(), e);
        }
    }
}
