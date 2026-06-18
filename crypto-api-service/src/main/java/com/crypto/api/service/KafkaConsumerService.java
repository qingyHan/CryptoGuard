package com.crypto.api.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.crypto.api.entity.StrategyConfig;
import com.crypto.api.websocket.WebSocketPushService;
import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.entity.ArbitrageAlertEvent;
import com.crypto.common.entity.DqRejectedTradeEvent;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * Kafka 消费者服务
 * <p>
 * 系统的数据消费终端，负责将 Flink 产生的预警和统计数据落地并推送。
 * </p>
 * 
 * <h3>核心职责：</h3>
 * <ol>
 *   <li><strong>预警处理</strong>: 消费 {@code crypto-alerts} &rarr; 写入 MySQL &rarr; 匹配策略更新触发信息 &rarr; WebSocket 推送。</li>
 *   <li><strong>市场统计</strong>: 消费 {@code crypto-market-stats} &rarr; WebSocket 广播。</li>
 *   <li><strong>套利机会</strong>: 消费 {@code crypto-arbitrage} &rarr; 直接 WebSocket 推送到套利工作台。</li>
 *   <li><strong>DQ 隔离事件</strong>: 消费 {@code crypto-trades-dq-quarantine} &rarr; 直接 WebSocket 推送到 DQ 工作台。</li>
 * </ol>
 * 
 * <h3>消费策略：</h3>
 * <ul>
 *   <li>消费者组: {@code crypto-api-service}</li>
 *   <li>并发数: 3 (默认配置)</li>
 *   <li>Offset提交: 自动提交 (Auto Commit)</li>
 * </ul>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@Service
public class KafkaConsumerService {

    private static final TypeReference<Map<String, Object>> STRING_OBJECT_MAP_TYPE = new TypeReference<>() {
    };

    private final AlertService alertService;
    private final StrategyService strategyService;
    private final WebSocketPushService webSocketPushService;
    private final ObjectMapper objectMapper;
    private final AlertExplanationService alertExplanationService;
    private final AlertNotificationRoutingService alertNotificationRoutingService;

    public KafkaConsumerService(AlertService alertService, 
                                 StrategyService strategyService,
                                 WebSocketPushService webSocketPushService,
                                 ObjectMapper objectMapper,
                                 AlertExplanationService alertExplanationService) {
        this(alertService, strategyService, webSocketPushService, objectMapper, alertExplanationService, null);
    }

    @Autowired
    public KafkaConsumerService(AlertService alertService,
                                 StrategyService strategyService,
                                 WebSocketPushService webSocketPushService,
                                 ObjectMapper objectMapper,
                                 AlertExplanationService alertExplanationService,
                                 AlertNotificationRoutingService alertNotificationRoutingService) {
        this.alertService = alertService;
        this.strategyService = strategyService;
        this.webSocketPushService = webSocketPushService;
        this.objectMapper = objectMapper;
        this.alertExplanationService = alertExplanationService;
        this.alertNotificationRoutingService = alertNotificationRoutingService;
    }

    /**
     * 消费预警消息
     * <p>
     * [P1-3 FIX] 使用 MANUAL ack 模式，确保消息在成功处理后才提交 offset。
     * 如果 saveAlert() 或推送异常，offset 不会被提交，消息将被重新消费。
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
                log.warn("解析预警消息失败：{}", message);
                ack.acknowledge(); // 无法解析的消息不值得重试
                return;
            }

            // 保存预警记录到MySQL数据库，并在服务层执行生命周期/去重/降噪
            AlertIngestionResult ingestionResult = alertService.ingestAlert(alertRecord);

            if (ingestionResult.persisted()) {
                AlertRecord persistedAlert = ingestionResult.alertRecord() == null ? alertRecord : ingestionResult.alertRecord();
                log.info("处理预警：status={}，id={}，交易对={}，类型={}",
                        ingestionResult.status(), persistedAlert.getId(), persistedAlert.getSymbol(), persistedAlert.getAlertType());

                // 匹配策略并更新触发信息（针对Flink生成的没有strategyId的预警）
                if (ingestionResult.status() == AlertIngestionResult.Status.CREATED
                        && persistedAlert.getStrategyId() == null) {
                    matchAndUpdateStrategy(persistedAlert);
                }

                if (ingestionResult.shouldNotify()) {
                    // 通过WebSocket推送给前端
                    webSocketPushService.pushAlert(persistedAlert);
                    // [E5 FIX] 补充按交易对推送，让订阅特定交易对的客户端也能收到预警
                    if (persistedAlert.getSymbol() != null) {
                        webSocketPushService.pushAlertToSymbol(persistedAlert.getSymbol(), persistedAlert);
                    }
                    if (persistedAlert.getAlertType() == AlertType.ARBITRAGE_OPPORTUNITY) {
                        ArbitrageAlertEvent arbitragePayload = toArbitrageAlertEvent(persistedAlert);
                        if (arbitragePayload != null) {
                            webSocketPushService.pushArbitrage(arbitragePayload);
                            webSocketPushService.pushArbitrageToSymbol(persistedAlert.getSymbol(), arbitragePayload);
                        }
                    }
                    log.debug("推送预警到WebSocket客户端：id={}", persistedAlert.getId());
                    if (alertNotificationRoutingService != null) {
                        alertNotificationRoutingService.routeAlert(persistedAlert);
                    }
                    // 对 HIGH/CRITICAL 预警异步触发 LLM 归因
                    triggerExplanationIfHighSeverity(persistedAlert);
                } else {
                    log.debug("重复预警已在服务层聚合，跳过实时推送：alertId={}，fingerprint={}",
                            persistedAlert.getAlertId(), persistedAlert.getFingerprint());
                }
            } else {
                log.debug("预警未落库（可能重复或无效），跳过推送：alertId={}", alertRecord.getAlertId());
            }

            // 成功处理后手动提交 offset
            ack.acknowledge();

        } catch (Exception e) {
            log.error("处理预警消息错误（offset 未提交，将重试）：{}", e.getMessage(), e);
            // 不调用 ack.acknowledge()，offset 不提交，Kafka 将重新投递消息
        }
    }

    /**
     * 匹配预警对应的策略并更新触发信息
     * <p>
     * 根据预警的类型和交易对，查找匹配的已启用策略，并更新其触发次数和最后触发时间。
     * </p>
     *
     * @param alert 预警记录
     */
    private void matchAndUpdateStrategy(AlertRecord alert) {
        try {
            // 根据预警类型转换为策略类型
            String strategyType = mapAlertTypeToStrategyType(alert.getAlertType());
            if (strategyType == null) {
                return;
            }

            // 查询匹配该交易对的启用策略
            List<StrategyConfig> strategies = strategyService.getStrategiesBySymbol(alert.getSymbol());

            for (StrategyConfig strategy : strategies) {
                if (strategyType.equals(strategy.getStrategyType())) {
                    // 更新策略触发信息
                    strategyService.updateTriggerInfo(strategy.getId());
                    log.info("更新策略触发信息: strategyId={}, strategyName={}, alertType={}",
                            strategy.getId(), strategy.getStrategyName(), alert.getAlertType());
                    break; // 只匹配第一个符合条件的策略
                }
            }
        } catch (Exception e) {
            log.warn("匹配策略失败: symbol={}, alertType={}, error={}",
                    alert.getSymbol(), alert.getAlertType(), e.getMessage());
        }
    }

    /**
     * 将预警类型映射为策略类型
     *
     * @param alertType 预警类型
     * @return 策略类型字符串
     */
    private String mapAlertTypeToStrategyType(AlertType alertType) {
        if (alertType == null) {
            return null;
        }
        return switch (alertType) {
            case PRICE_SPIKE -> "PRICE_SPIKE";
            case PRICE_DROP -> "PRICE_DROP";
            case VOLUME_ANOMALY -> "VOLUME_ANOMALY";
            case WHALE_TRADE -> "WHALE_TRADE";
            default -> null; // 其他类型暂不匹配策略
        };
    }

    /**
     * 消费市场统计数据
     * <p>
     * 接收市场统计数据并通过WebSocket广播
     *
     * @param message 统计数据JSON
     */
    @KafkaListener(topics = KafkaTopics.CRYPTO_MARKET_STATS, groupId = "crypto-api-service", containerFactory = "kafkaListenerContainerFactory")
    public void consumeMarketStats(String message, Acknowledgment ack) {
        try {
            log.debug("收到市场统计数据消息：{}", message);

            // 解析统计数据
            Map<String, Object> stats = objectMapper.readValue(message, STRING_OBJECT_MAP_TYPE);

            if (stats != null && !stats.isEmpty()) {
                webSocketPushService.pushMarketStats(stats);
                log.debug("推送市场统计数据到WebSocket客户端");
            }
            // [H-A2] 必须显式 ack，否则 MANUAL_IMMEDIATE 模式下 offset 永不推进
            ack.acknowledge();
        } catch (com.fasterxml.jackson.core.JsonProcessingException jpe) {
            // 反序列化失败属不可恢复，ack 跳过本条；DefaultErrorHandler 也会把其归到 notRetryable
            log.warn("市场统计数据反序列化失败，跳过：{}", jpe.getMessage());
            ack.acknowledge();
        } catch (Exception e) {
            log.error("处理市场统计数据消息错误：{}", e.getMessage(), e);
            // 抛出异常交由 DefaultErrorHandler 决定重试或 DLT；切勿吞 + 默默 ack
            throw new RuntimeException(e);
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
                log.warn("解析套利机会消息失败：{}", message);
                ack.acknowledge();
                return;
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
                log.warn("解析 DQ 隔离事件消息失败：{}", message);
                ack.acknowledge();
                return;
            }

            webSocketPushService.pushDqQuarantine(event);
            webSocketPushService.pushDqQuarantineToSymbol(event.getStdSymbol(), event);
            ack.acknowledge();
        } catch (Exception e) {
            log.error("处理 DQ 隔离事件消息错误（offset 未提交，将重试）：{}", e.getMessage(), e);
        }
    }

    private ArbitrageAlertEvent toArbitrageAlertEvent(AlertRecord alertRecord) {
        if (alertRecord == null || alertRecord.getAlertType() != AlertType.ARBITRAGE_OPPORTUNITY
                || alertRecord.getMetadata() == null) {
            return null;
        }
        String symbol = alertRecord.getSymbol();
        if (symbol == null || symbol.isBlank()) {
            return null;
        }
        Object lowExchange = alertRecord.getMetadata().get("minExchange");
        Object highExchange = alertRecord.getMetadata().get("maxExchange");
        if (lowExchange == null || highExchange == null) {
            return null;
        }
        return ArbitrageAlertEvent.builder()
                .symbol(symbol)
                .detectedAt(alertRecord.getTriggerTime() == null ? System.currentTimeMillis()
                        : DateTimeUtil.utcDateTimeToTimestamp(alertRecord.getTriggerTime()))
                .highExchange(String.valueOf(highExchange))
                .highPrice(toBigDecimal(alertRecord.getMetadata().get("maxPrice")))
                .lowExchange(String.valueOf(lowExchange))
                .lowPrice(toBigDecimal(alertRecord.getMetadata().get("minPrice")))
                .spread(toBigDecimal(alertRecord.getMetadata().get("spread")))
                .spreadPct(toPercentValueAsRatio(alertRecord.getMetadata().get("spreadPct")))
                .durationMs(toNullableLong(alertRecord.getMetadata().get("durationMs")))
                .exchangeCount(toNullableInt(alertRecord.getMetadata().get("exchangeCount")))
                .sourceType("mainline_alert")
                .sourceLabel("主链实时套利预警")
                .build();
    }

    private Long toNullableLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (Exception ex) {
            return null;
        }
    }

    private Integer toNullableInt(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (Exception ex) {
            return null;
        }
    }

    private java.math.BigDecimal toBigDecimal(Object value) {
        if (value instanceof java.math.BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof Number number) {
            return java.math.BigDecimal.valueOf(number.doubleValue());
        }
        if (value == null) {
            return java.math.BigDecimal.ZERO;
        }
        try {
            return new java.math.BigDecimal(String.valueOf(value));
        } catch (Exception ex) {
            return java.math.BigDecimal.ZERO;
        }
    }

    private java.math.BigDecimal toPercentValueAsRatio(Object value) {
        java.math.BigDecimal percentValue = toBigDecimal(value);
        if (percentValue.compareTo(java.math.BigDecimal.ZERO) == 0) {
            return java.math.BigDecimal.ZERO;
        }
        return percentValue.divide(
                java.math.BigDecimal.valueOf(100L),
                8,
                java.math.RoundingMode.HALF_UP);
    }

    private void triggerExplanationIfHighSeverity(AlertRecord alertRecord) {
        AlertSeverity severity = alertRecord.getSeverity();
        if (severity != AlertSeverity.HIGH && severity != AlertSeverity.CRITICAL) {
            return;
        }
        try {
            Map<String, Object> metadata = alertRecord.getMetadata();
            String type = alertRecord.getAlertType() != null
                    ? alertRecord.getAlertType().name() : "UNKNOWN";
            alertExplanationService.generateExplanationAsync(
                    alertRecord.getId(), type, metadata != null ? metadata : Map.of());
        } catch (Exception e) {
            log.debug("触发 LLM 归因失败(非阻塞): alertId={}, err={}",
                    alertRecord.getId(), e.getMessage());
        }
    }
}
