package com.crypto.api.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.crypto.api.entity.AlertNotificationDelivery;
import com.crypto.api.repository.AlertNotificationDeliveryMapper;
import com.crypto.api.port.outbound.RealtimeEventPublisher;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.entity.ArbitrageAlertEvent;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.JsonUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static com.crypto.api.service.AlertNotificationRoutingService.*;

/**
 * 已提交通知任务的唯一发送边界。每次只锁一条任务，其他副本跳过已锁行。
 * 外部调用受渠道超时约束；进程中断会释放事务锁，任务可重新领取。
 * 提供方不支持幂等时，发送成功但提交前崩溃仍可能重复，不能承诺恰好一次送达。
 */
@Slf4j
@Service
public class AlertNotificationDispatcher {
    private final AlertNotificationDeliveryMapper mapper;
    private final RealtimeEventPublisher webSocketPushService;
    private final AlertNotificationChannelClient channelClient;
    private final TransactionTemplate transaction;
    private final java.util.function.Supplier<LocalDateTime> clock;

    @Autowired
    public AlertNotificationDispatcher(AlertNotificationDeliveryMapper mapper,
            RealtimeEventPublisher webSocketPushService, AlertNotificationChannelClient channelClient,
            PlatformTransactionManager transactionManager) {
        this(mapper, webSocketPushService, channelClient, transactionManager, DateTimeUtil::nowUtc);
    }

    AlertNotificationDispatcher(AlertNotificationDeliveryMapper mapper,
            RealtimeEventPublisher webSocketPushService, AlertNotificationChannelClient channelClient,
            PlatformTransactionManager transactionManager, java.util.function.Supplier<LocalDateTime> clock) {
        this.mapper = mapper;
        this.webSocketPushService = webSocketPushService;
        this.channelClient = channelClient;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
        this.transaction.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Scheduled(fixedDelayString = "${crypto.notification.dispatch-interval-ms:1000}")
    public void dispatchPending() {
        dispatch(null, null, 50, STATUS_PENDING);
    }

    public Map<String, Object> retryFailedDeliveries(Long tenantId, Long userId, int limit) {
        return dispatch(tenantId, userId, Math.max(1, Math.min(limit, 100)), STATUS_FAILED);
    }

    private Map<String, Object> dispatch(Long tenantId, Long userId, int limit, String status) {
        QueryWrapper<AlertNotificationDelivery> query = eligible(tenantId, userId, status);
        query.orderByAsc("next_attempt_at", "id").last("LIMIT " + limit);
        List<AlertNotificationDelivery> candidates = mapper.selectList(query);
        int delivered = 0;
        int failed = 0;
        int skipped = 0;
        for (AlertNotificationDelivery candidate : candidates) {
            try {
                String outcome = transaction.execute(tx -> {
                    AlertNotificationDelivery row = mapper.selectOne(eligible(tenantId, userId, status)
                            .eq("id", candidate.getId()).last("LIMIT 1 FOR UPDATE SKIP LOCKED"));
                    return row == null ? null : deliver(row);
                });
                if (STATUS_DELIVERED.equals(outcome)) delivered++;
                else if (STATUS_FAILED.equals(outcome)) failed++;
                else skipped++;
            } catch (RuntimeException ex) {
                // 写回失败必须回滚；原任务保持可领取，而不是被误记为成功。
                failed++;
                log.error("通知任务分发事务失败: deliveryId={}, failureType={}",
                        candidate.getId(), ex.getClass().getSimpleName());
            }
        }
        return Map.of("scanned", candidates.size(), "delivered", delivered,
                "failed", failed, "skipped", skipped, "retriedAt", clock.get());
    }

    private QueryWrapper<AlertNotificationDelivery> eligible(Long tenantId, Long userId, String status) {
        QueryWrapper<AlertNotificationDelivery> query = new QueryWrapper<>();
        query.in("notification_type", AlertNotificationDelivery.TYPE_ALERT, AlertNotificationDelivery.TYPE_ALERT_EVENT)
                .eq("delivery_status", status)
                .and(q -> q.isNull("next_attempt_at").or().le("next_attempt_at", clock.get()));
        if (tenantId != null) query.eq("tenant_id", tenantId);
        if (userId != null) query.eq("user_id", userId).eq("notification_type", AlertNotificationDelivery.TYPE_ALERT);
        return query;
    }

    String deliver(AlertNotificationDelivery row) {
        LocalDateTime now = clock.get();
        AlertNotificationChannelClient.DeliveryAttempt attempt;
        try {
            if (AlertNotificationDelivery.TYPE_ALERT_EVENT.equals(row.getNotificationType())) {
                AlertRecord alert = JsonUtil.fromJsonOrThrow(row.getPayloadJson(), AlertRecord.class);
                webSocketPushService.pushAlert(alert);
                webSocketPushService.pushAlertToSymbol(alert.getSymbol(), alert);
                if (alert.getUserId() == null) {
                    ArbitrageAlertEvent arbitrage = toArbitrageAlertEvent(alert);
                    if (arbitrage != null) {
                        webSocketPushService.pushArbitrage(arbitrage);
                        webSocketPushService.pushArbitrageToSymbol(alert.getSymbol(), arbitrage);
                    }
                }
                attempt = AlertNotificationChannelClient.DeliveryAttempt.delivered("BROKER_ACCEPTED");
            } else {
                Map<String, Object> payload = JsonUtil.fromJsonToMap(row.getPayloadJson());
                if (payload.isEmpty()) throw new IllegalArgumentException("通知载荷为空，禁止重建伪造内容");
                if (CHANNEL_IN_APP_WEBSOCKET.equals(row.getChannel())) {
                    attempt = webSocketPushService.pushToUser(row.getUsername(), payload)
                            ? AlertNotificationChannelClient.DeliveryAttempt.delivered("BROKER_ACCEPTED")
                            : AlertNotificationChannelClient.DeliveryAttempt.failed("WEBSOCKET_PUSH_FAILED");
                } else if (now.getHour() >= 22 || now.getHour() < 7) {
                    // 静默期是延后发送，不是永久丢弃。
                    row.setNextAttemptAt((now.getHour() >= 22 ? now.toLocalDate().plusDays(1) : now.toLocalDate())
                            .atTime(7, 0));
                    row.setDeliveryStatus(STATUS_PENDING);
                    row.setRoutingReason("QUIET_HOURS_DEFERRED");
                    row.setUpdatedAt(now);
                    if (mapper.updateById(row) != 1) throw new IllegalStateException("静默延期写回失败");
                    return STATUS_PENDING;
                } else {
                    attempt = channelClient.sendPayload(row.getChannel(), payload,
                            row.getIdempotencyKey() == null ? "delivery:" + row.getId() : row.getIdempotencyKey());
                }
            }
        } catch (Exception ex) {
            attempt = AlertNotificationChannelClient.DeliveryAttempt.failed("DELIVERY_EXCEPTION");
        }
        int count = (row.getAttemptCount() == null ? 0 : row.getAttemptCount()) + 1;
        row.setAttemptCount(count);
        row.setDeliveryStatus(attempt.status());
        row.setRoutingReason(attempt.reason());
        row.setDeliveredAt(STATUS_DELIVERED.equals(attempt.status()) ? now : null);
        row.setNextAttemptAt(now.plusSeconds(Math.min(3600, 30L << Math.min(count - 1, 7))));
        row.setUpdatedAt(now);
        if (mapper.updateById(row) != 1) throw new IllegalStateException("通知任务写回失败");
        return attempt.status();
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
                .tenantId(alertRecord.getTenantId())
                .symbol(symbol)
                .detectedAt(alertRecord.getTriggerTime() == null ? System.currentTimeMillis()
                        : DateTimeUtil.utcDateTimeToTimestamp(alertRecord.getTriggerTime()))
                .highExchange(String.valueOf(highExchange))
                .highPrice(toBigDecimal(alertRecord.getMetadata().get("maxPrice")))
                .lowExchange(String.valueOf(lowExchange))
                .lowPrice(toBigDecimal(alertRecord.getMetadata().get("minPrice")))
                .spread(toBigDecimal(alertRecord.getMetadata().get("spread")))
                // 套利分析写入的是净价差百分数 netSpreadPct（已扣往返成本）；推送的 spreadPct 是比例（FR-38）。
                .spreadPct(toPercentValueAsRatio(alertRecord.getMetadata().get("netSpreadPct")))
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
            return null;
        }
        try {
            return new java.math.BigDecimal(String.valueOf(value));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /** 百分数转比例；缺失或无法解析时为 null（价差未知），不以 0 代替。 */
    private java.math.BigDecimal toPercentValueAsRatio(Object value) {
        java.math.BigDecimal percentValue = toBigDecimal(value);
        if (percentValue == null) {
            return null;
        }
        return percentValue.divide(
                java.math.BigDecimal.valueOf(100L),
                8,
                java.math.RoundingMode.HALF_UP);
    }
}
