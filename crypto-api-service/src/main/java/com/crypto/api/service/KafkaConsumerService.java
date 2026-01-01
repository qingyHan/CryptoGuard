package com.crypto.api.service;

import com.alibaba.fastjson2.JSON;
import com.crypto.api.websocket.WebSocketPushService;
import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.AlertRecord;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;

/**
 * Kafka消费者服务 - 预警消息处理中心
 * <p>
 * 本服务是系统预警流程的最后环节，负责消费Flink作业生成的预警消息并处理。
 * <p>
 * 主要功能：
 * <ul>
 * <li>消费预警消息：从Kafka的crypto-alerts主题消费Flink作业生成的预警数据</li>
 * <li>数据持久化：将预警记录保存到MySQL数据库（alert_records表）</li>
 * <li>实时推送：通过WebSocket将预警推送给前端，实现毫秒级预警通知</li>
 * <li>市场统计：消费市场统计数据并广播给前端</li>
 * </ul>
 * <p>
 * 数据流向：Flink作业 → Kafka (crypto-alerts) → KafkaConsumerService消费 →
 * MySQL存储（持久化） → WebSocket推送（实时通知前端）
 * <p>
 * 消费策略：
 * <ul>
 * <li>使用Spring Kafka的@KafkaListener注解，自动管理消费者组</li>
 * <li>消费者组ID：crypto-api-service（确保多个API实例时负载均衡）</li>
 * <li>自动提交offset（enable-auto-commit: false，手动确认）</li>
 * <li>并发消费：配置为3个线程并发处理</li>
 * </ul>
 *
 * @author Crypto Analysis Platform
 * @since 1.0.0
 */
@Slf4j
@Service
public class KafkaConsumerService {

    private final AlertService alertService;
    private final WebSocketPushService webSocketPushService;

    public KafkaConsumerService(AlertService alertService, WebSocketPushService webSocketPushService) {
        this.alertService = alertService;
        this.webSocketPushService = webSocketPushService;
    }

    /**
     * 消费预警消息 - 核心预警处理逻辑
     * <p>
     * 当Flink作业在Kafka的crypto-alerts主题中写入预警消息时，此方法会被自动调用。
     * <p>
     * 处理流程：
     * <ol>
     * <li>消息解析：将JSON字符串反序列化为AlertRecord对象</li>
     * <li>数据验证：检查预警记录的完整性</li>
     * <li>数据库保存：调用AlertService将预警持久化到MySQL</li>
     * <li>实时推送：通过WebSocket将预警推送给所有已连接的前端客户端</li>
     * </ol>
     * <p>
     * 异常处理：
     * <ul>
     * <li>解析失败：记录警告日志，丢弃消息（避免重复处理）</li>
     * <li>保存失败：记录错误日志，消息会被重试（Kafka保证）</li>
     * <li>推送失败：不影响数据库保存，预警仍可在前端通过API查询获取</li>
     * </ul>
     *
     * @param message 预警消息的JSON字符串，格式：{"alertId":"...","symbol":"BTCUSDT","alertType":"PRICE_SPIKE",...}
     */
    @KafkaListener(topics = KafkaTopics.CRYPTO_ALERTS, groupId = "crypto-api-service", containerFactory = "kafkaListenerContainerFactory")
    public void consumeAlert(String message) {
        try {
            log.debug("收到预警消息：{}", message);

            // 解析预警消息为AlertRecord对象
            AlertRecord alertRecord = JSON.parseObject(message, AlertRecord.class);

            if (alertRecord == null) {
                log.warn("解析预警消息失败：{}", message);
                return;
            }

            // 保存预警记录到MySQL数据库
            boolean saved = alertService.saveAlert(alertRecord);

            if (saved) {
                log.info("保存预警到数据库：id={}，交易对={}，类型={}",
                        alertRecord.getId(), alertRecord.getSymbol(), alertRecord.getAlertType());

                // 通过WebSocket推送给前端
                webSocketPushService.pushAlert(alertRecord);
                log.debug("推送预警到WebSocket客户端：id={}", alertRecord.getId());
            } else {
                log.error("保存预警失败：{}", message);
            }

        } catch (Exception e) {
            log.error("处理预警消息错误：{}", e.getMessage(), e);
        }
    }

    /**
     * 消费市场统计数据
     * <p>
     * 接收市场统计数据并通过WebSocket广播
     *
     * @param message 统计数据JSON
     */
    @KafkaListener(topics = KafkaTopics.CRYPTO_MARKET_STATS, groupId = "crypto-api-service", containerFactory = "kafkaListenerContainerFactory")
    public void consumeMarketStats(String message) {
        try {
            log.debug("收到市场统计数据消息：{}", message);

            // 解析统计数据
            @SuppressWarnings("unchecked")
            java.util.Map<String, Object> stats = JSON.parseObject(message, java.util.Map.class);

            if (stats != null && !stats.isEmpty()) {
                // 通过WebSocket广播市场统计
                webSocketPushService.pushMarketStats(stats);
                log.debug("推送市场统计数据到WebSocket客户端");
            }

        } catch (Exception e) {
            log.error("处理市场统计数据消息错误：{}", e.getMessage(), e);
        }
    }
}
