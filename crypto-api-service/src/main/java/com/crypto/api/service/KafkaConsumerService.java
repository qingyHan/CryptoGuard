package com.crypto.api.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.crypto.api.port.outbound.RealtimeEventPublisher;
import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.entity.ArbitrageAlertEvent;
import com.crypto.common.entity.DqRejectedTradeEvent;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;


/**
 * Kafka 消费者服务
 * <p>
 * 系统的数据消费终端，负责将 Flink 产生的预警和统计数据落地并推送。
 * </p>
 * 
 * <h3>核心职责：</h3>
 * <ol>
 * <li><strong>预警处理</strong>: 消费 {@code crypto-alerts} &rarr; 写入 MySQL &rarr; 按告警权限范围推送。</li>
 * <li><strong>套利机会</strong>: 消费 {@code crypto-arbitrage} &rarr; 直接 WebSocket 推送到套利工作台。</li>
 * <li><strong>DQ 隔离事件</strong>: 消费 {@code crypto-trades-dq-quarantine} &rarr; 直接 WebSocket 推送到 DQ 工作台。</li>
 * </ol>
 * 
 * <h3>消费策略：</h3>
 * <ul>
 * <li>消费者组: {@code crypto-api-service}</li>
 * <li>并发数: 3 (默认配置)</li>
 * <li>Offset提交: 成功处理后手动提交，失败交由容器重试并投递 DLT</li>
 * </ul>
 */
@Slf4j
@Service
public class KafkaConsumerService {

    private final AlertService alertService;
    private final RealtimeEventPublisher webSocketPushService;
    private final ObjectMapper objectMapper;
    private final AlertLatencyMetricsService alertLatencyMetricsService;

    public KafkaConsumerService(AlertService alertService,
            RealtimeEventPublisher webSocketPushService, ObjectMapper objectMapper) {
        this(alertService, webSocketPushService, objectMapper, null);
    }

    @Autowired
    public KafkaConsumerService(AlertService alertService,
            RealtimeEventPublisher webSocketPushService, ObjectMapper objectMapper,
            AlertLatencyMetricsService alertLatencyMetricsService) {
        this.alertService = alertService;
        this.webSocketPushService = webSocketPushService;
        this.objectMapper = objectMapper;
        this.alertLatencyMetricsService = alertLatencyMetricsService;
    }

    /**
     * 消费预警消息
     * <p>
     * 使用 MANUAL ack 模式，确保消息在成功处理后才提交 offset。
     * 告警及通知任务共同提交后确认 offset；实际投递由持久化队列恢复。
     * </p>
     *
     * @param message 预警 JSON 字符串
     * @param ack     Kafka 手动确认句柄
     */
    @KafkaListener(topics = KafkaTopics.CRYPTO_ALERTS, groupId = "crypto-api-service", containerFactory = "kafkaListenerContainerFactory")
    public void consumeAlert(String message, Acknowledgment ack) {
        try {
            log.debug("收到预警消息：{}", message);

            // 解析预警消息为AlertRecord对象
            AlertRecord alertRecord = objectMapper.readValue(message, AlertRecord.class);

            if (alertRecord == null) {
                throw new IllegalArgumentException("alert_payload_required");
            }
            if (alertRecord.getAlertId() == null || alertRecord.getAlertId().isBlank()) {
                throw new IllegalArgumentException("alert_event_identity_required");
            }
            if (alertLatencyMetricsService != null) {
                alertLatencyMetricsService.record(alertRecord);
            }

            // 保存预警记录到MySQL数据库，并在服务层执行生命周期/去重/降噪
            AlertIngestionResult ingestionResult = alertService.ingestAlert(alertRecord);

            if (ingestionResult.persisted()) {
                AlertRecord persistedAlert = ingestionResult.alertRecord() == null ? alertRecord : ingestionResult.alertRecord();
                log.info("处理预警：status={}，id={}，交易对={}，类型={}",
                        ingestionResult.status(), persistedAlert.getId(), persistedAlert.getSymbol(), persistedAlert.getAlertType());

                // 通知意图已与告警共同提交，投递失败由持久化队列恢复。
            } else {
                log.debug("预警未落库（可能重复或无效），跳过推送：alertId={}", alertRecord.getAlertId());
            }

            // 成功处理后手动提交 offset
            ack.acknowledge();

        } catch (Exception e) {
            log.error("处理预警消息错误（offset 未提交，将重试）：{}", e.getMessage(), e);
            // 必须向 DefaultErrorHandler 抛出异常；仅不 ack 不会触发容器重试策略。
            throw new IllegalStateException("alert_message_processing_failed", e);
        }
    }

    /**
     * 消费独立套利作业的套利机会消息。
     */
    @KafkaListener(topics = KafkaTopics.CRYPTO_ARBITRAGE, groupId = "crypto-api-service", containerFactory = "kafkaListenerContainerFactory")
    public void consumeArbitrage(String message, Acknowledgment ack) {
        try {
            log.debug("收到套利机会消息：{}", message);
            ArbitrageAlertEvent event = objectMapper.readValue(message, ArbitrageAlertEvent.class);
            if (event == null || event.getSymbol() == null || event.getSymbol().isBlank()) {
                throw new IllegalArgumentException("arbitrage_symbol_required");
            }
            if (event.getSourceType() == null || event.getSourceType().isBlank()) {
                event.setSourceType("independent_job");
            }
            if (event.getSourceLabel() == null || event.getSourceLabel().isBlank()) {
                event.setSourceLabel("独立套利作业");
            }

            webSocketPushService.pushArbitrage(event);
            webSocketPushService.pushArbitrageToSymbol(event.getSymbol(), event);
            ack.acknowledge();
        } catch (Exception e) {
            log.error("处理套利机会消息错误（offset 未提交，将重试）：{}", e.getMessage(), e);
            throw new IllegalStateException("arbitrage_message_processing_failed", e);
        }
    }

    /**
     * 消费 DQ 隔离事件消息。
     */
    @KafkaListener(topics = KafkaTopics.CRYPTO_TRADES_DQ_QUARANTINE, groupId = "crypto-api-service", containerFactory = "kafkaListenerContainerFactory")
    public void consumeDqQuarantine(String message, Acknowledgment ack) {
        try {
            log.debug("收到 DQ 隔离事件消息：{}", message);
            DqRejectedTradeEvent event = objectMapper.readValue(message, DqRejectedTradeEvent.class);
            if (event == null || event.getStdSymbol() == null || event.getStdSymbol().isBlank()) {
                throw new IllegalArgumentException("dq_symbol_required");
            }

            webSocketPushService.pushDqQuarantine(event);
            webSocketPushService.pushDqQuarantineToSymbol(event.getStdSymbol(), event);
            ack.acknowledge();
        } catch (Exception e) {
            log.error("处理 DQ 隔离事件消息错误（offset 未提交，将重试）：{}", e.getMessage(), e);
            throw new IllegalStateException("dq_message_processing_failed", e);
        }
    }


}
