package com.crypto.api.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.crypto.api.config.NotificationProperties;
import com.crypto.api.entity.AlertNotificationDelivery;
import com.crypto.api.repository.AlertNotificationDeliveryMapper;
import com.crypto.api.port.outbound.RealtimeEventPublisher;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.entity.ArbitrageAlertEvent;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.JsonUtil;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

import static com.crypto.api.service.AlertNotificationRoutingService.*;

/**
 * 已提交通知任务的唯一发送边界。每次只锁一条任务，其他副本跳过已锁行。
 * 外送前提交认领身份，外送后只允许当前持有者写回；进程中断后可在租约到期时接管。
 * 提供方不支持幂等时，发送成功但提交前崩溃仍可能重复，不能承诺恰好一次送达。
 */
@Slf4j
@Service
public final class AlertNotificationDispatcher {
    private final AlertNotificationDeliveryMapper mapper;
    private final RealtimeEventPublisher webSocketPushService;
    private final AlertNotificationChannelClient channelClient;
    private final AlertNotificationRecipientAccess recipients;
    private final TransactionTemplate transaction;
    private final java.util.function.Supplier<LocalDateTime> clock;
    private final int maxAttempts;
    private final MeterRegistry meterRegistry;
    private final Duration claimLease;

    /** C-09：尝试次数用尽、不再重试的投递。 */
    public static final String STATUS_DEAD_LETTER = "DEAD_LETTER";

    @Autowired
    public AlertNotificationDispatcher(AlertNotificationDeliveryMapper mapper,
            RealtimeEventPublisher webSocketPushService, AlertNotificationChannelClient channelClient,
            AlertNotificationRecipientAccess recipients,
            PlatformTransactionManager transactionManager, com.crypto.api.config.NotificationProperties properties,
            ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this(mapper, webSocketPushService, channelClient, recipients, transactionManager, DateTimeUtil::nowUtc,
                properties.getMaxAttempts(),
                meterRegistryProvider == null ? null : meterRegistryProvider.getIfAvailable(), properties.getClaimLeaseMs());
    }

    public AlertNotificationDispatcher(AlertNotificationDeliveryMapper mapper,
            RealtimeEventPublisher webSocketPushService, AlertNotificationChannelClient channelClient,
            AlertNotificationRecipientAccess recipients,
            PlatformTransactionManager transactionManager, com.crypto.api.config.NotificationProperties properties) {
        this(mapper, webSocketPushService, channelClient, recipients, transactionManager, DateTimeUtil::nowUtc,
                properties.getMaxAttempts(), null, properties.getClaimLeaseMs());
    }

    AlertNotificationDispatcher(AlertNotificationDeliveryMapper mapper,
            RealtimeEventPublisher webSocketPushService, AlertNotificationChannelClient channelClient,
            AlertNotificationRecipientAccess recipients,
            PlatformTransactionManager transactionManager, java.util.function.Supplier<LocalDateTime> clock,
            int maxAttempts) {
        this(mapper, webSocketPushService, channelClient, recipients, transactionManager, clock, maxAttempts, null);
    }

    AlertNotificationDispatcher(AlertNotificationDeliveryMapper mapper,
            RealtimeEventPublisher webSocketPushService, AlertNotificationChannelClient channelClient,
            AlertNotificationRecipientAccess recipients,
            PlatformTransactionManager transactionManager, java.util.function.Supplier<LocalDateTime> clock,
            int maxAttempts, MeterRegistry meterRegistry) {
        this(mapper, webSocketPushService, channelClient, recipients, transactionManager, clock,
                maxAttempts, meterRegistry, new NotificationProperties().getClaimLeaseMs());
    }

    AlertNotificationDispatcher(AlertNotificationDeliveryMapper mapper,
            RealtimeEventPublisher webSocketPushService, AlertNotificationChannelClient channelClient,
            AlertNotificationRecipientAccess recipients,
            PlatformTransactionManager transactionManager, Supplier<LocalDateTime> clock,
            int maxAttempts, MeterRegistry meterRegistry, long claimLeaseMs) {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("crypto.notification.max-attempts must be at least 1");
        }
        if (claimLeaseMs < 1) {
            throw new IllegalArgumentException("crypto.notification.claim-lease-ms must be positive");
        }
        this.claimLease = Duration.ofMillis(claimLeaseMs);
        this.maxAttempts = maxAttempts;
        this.mapper = mapper;
        this.webSocketPushService = webSocketPushService;
        this.channelClient = channelClient;
        this.recipients = recipients;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
        this.meterRegistry = meterRegistry;
        this.transaction.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Scheduled(fixedDelayString = "${crypto.notification.dispatch-interval-ms:1000}", scheduler = "notificationScheduler")
    public void dispatchPending() {
        dispatch(null, null, 50, STATUS_PENDING);
    }

    Map<String, Object> retryFailedDeliveries(Long tenantId, Long userId, int limit) {
        return dispatch(tenantId, userId, Math.max(1, Math.min(limit, 100)), STATUS_FAILED);
    }

    private Map<String, Object> dispatch(Long tenantId, Long userId, int limit, String status) {
        QueryWrapper<AlertNotificationDelivery> query = eligible(tenantId, userId, status);
        query.orderByAsc("next_attempt_at", "id").last("LIMIT " + limit);
        List<AlertNotificationDelivery> candidates = mapper.selectList(query);
        int delivered = 0;
        int failed = 0;
        int skipped = 0;
        int deadLettered = 0;
        for (AlertNotificationDelivery candidate : candidates) {
            try {
                String outcome = dispatchCandidate(tenantId, userId, status, candidate.getId());
                if (STATUS_DELIVERED.equals(outcome)) delivered++;
                else if (STATUS_FAILED.equals(outcome)) failed++;
                else if (STATUS_DEAD_LETTER.equals(outcome)) deadLettered++;
                else skipped++;
            } catch (RuntimeException ex) {
                // 写回失败必须回滚；原任务保持可领取，而不是被误记为成功。
                failed++;
                log.error("通知任务分发事务失败: deliveryId={}, failureType={}",
                        candidate.getId(), ex.getClass().getSimpleName());
            }
        }
        return Map.of("scanned", candidates.size(), "delivered", delivered,
                "failed", failed, "deadLettered", deadLettered, "skipped", skipped, "retriedAt", clock.get());
    }

    private record ClaimedDelivery(String completedOutcome, AlertNotificationDelivery row, Map<String, Object> payload) {
        static ClaimedDelivery completed(String outcome) {
            return new ClaimedDelivery(outcome, null, null);
        }

        static ClaimedDelivery external(AlertNotificationDelivery row, Map<String, Object> payload) {
            return new ClaimedDelivery(null, row, payload);
        }
    }

    private String dispatchCandidate(Long tenantId, Long userId, String status, Long candidateId) {
        return dispatchCandidate(eligible(tenantId, userId, status).eq("id", candidateId));
    }

    String dispatchDigest(Long candidateId) {
        return dispatchCandidate(new QueryWrapper<AlertNotificationDelivery>()
                .eq("id", candidateId)
                .eq("notification_type", AlertNotificationDelivery.TYPE_ALERT_DIGEST)
                .in("delivery_status", STATUS_PENDING, STATUS_FAILED)
                .and(q -> q.isNull("next_attempt_at").or().le("next_attempt_at", clock.get())));
    }

    private String dispatchCandidate(QueryWrapper<AlertNotificationDelivery> eligibility) {
        ClaimedDelivery claimed = transaction.execute(tx -> {
            AlertNotificationDelivery row = mapper.selectOne(eligibility.last("LIMIT 1 FOR UPDATE SKIP LOCKED"));
            if (row == null) {
                return null;
            }
            if (isExternalHttpChannel(row)) {
                return claimExternalDelivery(row);
            }
            return ClaimedDelivery.completed(deliver(row));
        });
        if (claimed == null) {
            return null;
        }
        if (claimed.completedOutcome() != null) {
            return claimed.completedOutcome();
        }
        AlertNotificationDelivery row = claimed.row();
        AlertNotificationChannelClient.DeliveryAttempt attempt;
        try {
            attempt = channelClient.sendPayload(
                    row.getChannel(),
                    claimed.payload(),
                    outboundIdempotencyKey(row));
        } catch (RuntimeException ex) {
            attempt = AlertNotificationChannelClient.DeliveryAttempt.failed("DELIVERY_EXCEPTION");
        }
        final AlertNotificationChannelClient.DeliveryAttempt finalAttempt = attempt;
        return transaction.execute(tx -> {
            AlertNotificationDelivery owned = mapper.selectOne(new QueryWrapper<AlertNotificationDelivery>()
                    .eq("id", row.getId()).eq("claim_token", row.getClaimToken())
                    .eq("delivery_status", row.getDeliveryStatus())
                    .last("LIMIT 1 FOR UPDATE"));
            if (owned == null) {
                if (meterRegistry != null) {
                    meterRegistry.counter("notification.delivery.ownership_lost").increment();
                }
                log.warn("通知认领已被接管，忽略旧执行者结果: deliveryId={}", row.getId());
                return null;
            }
            return finalizeDelivery(owned, finalAttempt, clock.get(), false);
        });
    }

    private boolean isExternalHttpChannel(AlertNotificationDelivery row) {
        return !AlertNotificationDelivery.TYPE_ALERT_EVENT.equals(row.getNotificationType())
                && !CHANNEL_IN_APP_WEBSOCKET.equals(row.getChannel());
    }

    private ClaimedDelivery claimExternalDelivery(AlertNotificationDelivery row) {
        LocalDateTime now = clock.get();
        row.setClaimToken(null);
        if (!recipients.allows(row)) {
            row.setDeliveryStatus(STATUS_SKIPPED);
            row.setRoutingReason(AlertNotificationRecipientAccess.RECIPIENT_SCOPE_CHANGED);
            row.setNextAttemptAt(null);
            row.setUpdatedAt(now);
            if (mapper.updateById(row) != 1) throw new IllegalStateException("通知任务写回失败");
            return ClaimedDelivery.completed(STATUS_SKIPPED);
        }
        Map<String, Object> payload = JsonUtil.fromJsonToMap(row.getPayloadJson());
        if (payload.isEmpty()) {
            return ClaimedDelivery.completed(
                    finalizeDelivery(row, AlertNotificationChannelClient.DeliveryAttempt.failed("DELIVERY_EXCEPTION"), now));
        }
        // 日摘要由自己的 UTC cron 决定发送时间，普通告警继续遵守静默期。
        if (!AlertNotificationDelivery.TYPE_ALERT_DIGEST.equals(row.getNotificationType())
                && (now.getHour() >= 22 || now.getHour() < 7)) {
            row.setNextAttemptAt((now.getHour() >= 22 ? now.toLocalDate().plusDays(1) : now.toLocalDate())
                    .atTime(7, 0));
            row.setDeliveryStatus(STATUS_PENDING);
            row.setRoutingReason("QUIET_HOURS_DEFERRED");
            row.setUpdatedAt(now);
            if (mapper.updateById(row) != 1) throw new IllegalStateException("静默延期写回失败");
            return ClaimedDelivery.completed(STATUS_PENDING);
        }
        int attempts = row.getAttemptCount() == null ? 0 : row.getAttemptCount();
        if (attempts >= maxAttempts) {
            return ClaimedDelivery.completed(finalizeDelivery(row,
                    AlertNotificationChannelClient.DeliveryAttempt.failed("CLAIM_ATTEMPTS_EXHAUSTED"), now, false));
        }
        // 外送尝试先落账，崩溃或迟到结果不能使尝试次数回退。
        row.setAttemptCount(attempts + 1);
        row.setClaimToken(UUID.randomUUID().toString());
        row.setNextAttemptAt(now.plus(claimLease));
        row.setUpdatedAt(now);
        if (mapper.updateById(row) != 1) throw new IllegalStateException("通知任务认领写回失败");
        return ClaimedDelivery.external(row, payload);
    }

    private String outboundIdempotencyKey(AlertNotificationDelivery row) {
        String base = row.getIdempotencyKey() == null ? "delivery:" + row.getId() : row.getIdempotencyKey();
        if (!AlertNotificationDelivery.TYPE_ALERT_DIGEST.equals(row.getNotificationType())) {
            return base;
        }
        String suffix = ":t" + row.getTenantId() + ":u" + row.getUserId();
        return base.endsWith(suffix) ? base : base + suffix;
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
        // 账户查询失败交由分发事务回滚，留待后续重新领取。
        if (!recipients.allows(row)) {
            row.setDeliveryStatus(STATUS_SKIPPED);
            row.setRoutingReason(AlertNotificationRecipientAccess.RECIPIENT_SCOPE_CHANGED);
            row.setNextAttemptAt(null);
            row.setUpdatedAt(now);
            if (mapper.updateById(row) != 1) throw new IllegalStateException("通知任务写回失败");
            return STATUS_SKIPPED;
        }
        AlertNotificationChannelClient.DeliveryAttempt attempt;
        try {
            if (AlertNotificationDelivery.TYPE_ALERT_EVENT.equals(row.getNotificationType())) {
                AlertRecord alert = JsonUtil.fromJsonOrThrow(row.getPayloadJson(), AlertRecord.class);
                if (!Objects.equals(row.getTenantId(), alert.getTenantId())
                        || !Objects.equals(row.getUserId(), alert.getUserId())) {
                    throw new IllegalArgumentException("告警事件与通知任务的归属不一致");
                }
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
                    attempt = webSocketPushService.pushToUser(row.getTenantId(), row.getUserId(), payload)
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
        } catch (RuntimeException ex) {
            attempt = AlertNotificationChannelClient.DeliveryAttempt.failed("DELIVERY_EXCEPTION");
        }
        return finalizeDelivery(row, attempt, now);
    }

    private String finalizeDelivery(AlertNotificationDelivery row,
            AlertNotificationChannelClient.DeliveryAttempt attempt, LocalDateTime now) {
        return finalizeDelivery(row, attempt, now, true);
    }

    private String finalizeDelivery(AlertNotificationDelivery row,
            AlertNotificationChannelClient.DeliveryAttempt attempt, LocalDateTime now, boolean countAttempt) {
        int count = (row.getAttemptCount() == null ? 0 : row.getAttemptCount()) + (countAttempt ? 1 : 0);
        row.setAttemptCount(count);
        row.setClaimToken(null);
        row.setDeliveredAt(STATUS_DELIVERED.equals(attempt.status()) ? now : null);
        if (STATUS_FAILED.equals(attempt.status()) && count >= maxAttempts) {
            // C-09：次数用尽进入死信，保留载荷与最后一次失败原因，不再排入重试
            row.setDeliveryStatus(STATUS_DEAD_LETTER);
            row.setRoutingReason("MAX_ATTEMPTS_EXHAUSTED:" + attempt.reason());
            row.setNextAttemptAt(null);
            if (meterRegistry != null) {
                String channelTag = row.getChannel() == null || row.getChannel().isBlank() ? "UNKNOWN" : row.getChannel();
                meterRegistry.counter("notification.delivery.dead_letter", "channel", channelTag).increment();
            }
            log.warn("通知投递次数用尽，进入死信: id={}, channel={}, attempts={}", row.getId(), row.getChannel(), count);
        } else {
            row.setDeliveryStatus(attempt.status());
            row.setRoutingReason(attempt.reason());
            row.setNextAttemptAt(now.plusSeconds(Math.min(3600, 30L << Math.min(count - 1, 7))));
        }
        row.setUpdatedAt(now);
        if (mapper.updateById(row) != 1) throw new IllegalStateException("通知任务写回失败");
        return row.getDeliveryStatus();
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
