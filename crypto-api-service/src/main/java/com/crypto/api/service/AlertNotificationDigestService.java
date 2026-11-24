package com.crypto.api.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.crypto.api.config.NotificationProperties;
import com.crypto.api.entity.AlertNotificationDelivery;
import com.crypto.api.entity.AlertNotificationRule;
import com.crypto.api.repository.AlertNotificationDeliveryMapper;
import com.crypto.api.repository.AlertNotificationRuleMapper;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.JsonUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * 将上一 UTC 自然日的非严重告警聚合成用户级邮件摘要。
 *
 * <p>摘要只消费已成功进入站内通知的审计记录，并要求存在显式启用的邮件规则。每个用户和窗口使用稳定
 * 幂等键；载荷在外送前持久化，使进程崩溃或提供方失败后仍能按原内容重试。</p>
 */
@Slf4j
@Service
public class AlertNotificationDigestService {

    static final String STATUS_PENDING = "PENDING";
    private static final String RECIPIENT_SCOPE_CHANGED = "DIGEST_" + AlertNotificationRecipientAccess.RECIPIENT_SCOPE_CHANGED;

    private final NotificationProperties properties;
    private final AlertNotificationDeliveryMapper deliveryMapper;
    private final AlertNotificationRuleMapper ruleMapper;
    private final AlertNotificationChannelClient channelClient;
    private final AlertNotificationRecipientAccess recipients;
    private final Supplier<LocalDateTime> utcClock;

    @Autowired
    public AlertNotificationDigestService(
            NotificationProperties properties,
            AlertNotificationDeliveryMapper deliveryMapper,
            AlertNotificationRuleMapper ruleMapper,
            AlertNotificationChannelClient channelClient,
            AlertNotificationRecipientAccess recipients) {
        this(properties, deliveryMapper, ruleMapper, channelClient, recipients, DateTimeUtil::nowUtc);
    }

    AlertNotificationDigestService(
            NotificationProperties properties,
            AlertNotificationDeliveryMapper deliveryMapper,
            AlertNotificationRuleMapper ruleMapper,
            AlertNotificationChannelClient channelClient,
            AlertNotificationRecipientAccess recipients,
            Supplier<LocalDateTime> utcClock) {
        this.properties = properties;
        this.deliveryMapper = deliveryMapper;
        this.ruleMapper = ruleMapper;
        this.channelClient = channelClient;
        this.recipients = recipients;
        this.utcClock = utcClock == null ? DateTimeUtil::nowUtc : utcClock;
    }

    DigestRunResult deliverPreviousDayDigest() {
        if (!channelClient.isConfigured(AlertNotificationRoutingService.CHANNEL_EMAIL)) {
            return new DigestRunResult(0, 0, 0, 0, "EMAIL_NOT_CONFIGURED");
        }

        LocalDate digestDate = nowUtc().toLocalDate().minusDays(1);
        LocalDateTime windowStart = digestDate.atStartOfDay();
        LocalDateTime windowEnd = digestDate.plusDays(1).atStartOfDay();
        int retried = retryPersistedDigests(windowStart);
        CandidateBatch candidateBatch = loadCandidates(windowStart, windowEnd);
        List<AlertNotificationRule> emailRules = loadEmailRules();

        Map<AlertNotificationDigestComposer.DigestRecipient, List<AlertNotificationDelivery>> grouped =
                candidateBatch.deliveries().stream()
                .filter(candidate -> AlertNotificationDigestComposer.matchesAnyEmailRule(candidate, emailRules))
                .collect(Collectors.groupingBy(
                        candidate -> new AlertNotificationDigestComposer.DigestRecipient(
                                candidate.getTenantId(), candidate.getUserId(), candidate.getUsername()),
                        LinkedHashMap::new,
                        Collectors.toList()));

        int delivered = 0;
        int failed = 0;
        int skipped = 0;
        for (Map.Entry<AlertNotificationDigestComposer.DigestRecipient,
                List<AlertNotificationDelivery>> entry : grouped.entrySet()) {
            AlertNotificationChannelClient.DeliveryAttempt attempt = deliverGroup(
                    entry.getKey(), entry.getValue(), windowStart, windowEnd, candidateBatch.truncated());
            if (AlertNotificationRoutingService.STATUS_DELIVERED.equals(attempt.status())) {
                delivered++;
            } else if (AlertNotificationRoutingService.STATUS_FAILED.equals(attempt.status())) {
                failed++;
            } else {
                skipped++;
            }
        }
        DigestRunResult result = new DigestRunResult(grouped.size(), delivered, failed, skipped, "COMPLETED");
        log.info("告警邮件摘要任务完成: date={}, retried={}, result={}", digestDate, retried, result);
        return result;
    }

    private int retryPersistedDigests(LocalDateTime currentWindowStart) {
        int retryLimit = clamp(properties.getDigest().getRetryLimit(), 1, 200);
        QueryWrapper<AlertNotificationDelivery> wrapper = new QueryWrapper<>();
        wrapper.eq("notification_type", AlertNotificationDelivery.TYPE_ALERT_DIGEST)
                .in("delivery_status", STATUS_PENDING, AlertNotificationRoutingService.STATUS_FAILED)
                .lt("window_start", currentWindowStart)
                .orderByAsc("updated_at", "id")
                .last("LIMIT " + retryLimit);
        List<AlertNotificationDelivery> deliveries = safeList(deliveryMapper.selectList(wrapper));
        for (AlertNotificationDelivery delivery : deliveries) {
            deliverPersisted(delivery);
        }
        return deliveries.size();
    }

    private CandidateBatch loadCandidates(
            LocalDateTime windowStart,
            LocalDateTime windowEnd) {
        int candidateLimit = clamp(properties.getDigest().getCandidateLimit(), 1, 20_000);
        QueryWrapper<AlertNotificationDelivery> wrapper = new QueryWrapper<>();
        wrapper.eq("notification_type", AlertNotificationDelivery.TYPE_ALERT)
                .eq("channel", AlertNotificationRoutingService.CHANNEL_IN_APP_WEBSOCKET)
                .in("delivery_status",
                        AlertNotificationRoutingService.STATUS_DELIVERED,
                        AlertNotificationRoutingService.STATUS_READ)
                .ne("severity", AlertSeverity.CRITICAL.name())
                .isNotNull("user_id")
                .ge("created_at", windowStart)
                .lt("created_at", windowEnd)
                .orderByAsc("created_at", "id")
                .last("LIMIT " + (candidateLimit + 1));
        List<AlertNotificationDelivery> rows = safeList(deliveryMapper.selectList(wrapper));
        boolean truncated = rows.size() > candidateLimit;
        List<AlertNotificationDelivery> bounded = truncated ? rows.subList(0, candidateLimit) : rows;
        return new CandidateBatch(AlertNotificationDigestComposer.deduplicate(bounded), truncated);
    }

    private List<AlertNotificationRule> loadEmailRules() {
        QueryWrapper<AlertNotificationRule> wrapper = new QueryWrapper<>();
        wrapper.eq("enabled", true)
                .eq("channel", AlertNotificationRoutingService.CHANNEL_EMAIL)
                .orderByDesc("user_id")
                .orderByAsc("id");
        return safeList(ruleMapper.selectList(wrapper));
    }

    private AlertNotificationChannelClient.DeliveryAttempt deliverGroup(
            AlertNotificationDigestComposer.DigestRecipient key,
            List<AlertNotificationDelivery> deliveries,
            LocalDateTime windowStart,
            LocalDateTime windowEnd,
            boolean candidateWindowTruncated) {
        String idempotencyKey = "alert-digest:" + windowStart.toLocalDate();
        AlertNotificationDelivery existing = findDigest(key, idempotencyKey);
        if (existing != null) {
            return deliverPersisted(existing);
        }

        Map<String, Object> payload = AlertNotificationDigestComposer.buildPayload(
                key,
                deliveries,
                windowStart,
                windowEnd,
                idempotencyKey,
                candidateWindowTruncated,
                clamp(properties.getDigest().getTopSymbolLimit(), 1, 20),
                nowUtc());
        LocalDateTime now = nowUtc();
        AlertNotificationDelivery digest = AlertNotificationDelivery.builder()
                .tenantId(key.tenantId())
                .userId(key.userId())
                .username(key.username())
                .alertId(idempotencyKey)
                .symbol("MULTI")
                .severity(AlertNotificationDigestComposer.highestSeverity(deliveries).name())
                .channel(AlertNotificationRoutingService.CHANNEL_EMAIL)
                .deliveryStatus(STATUS_PENDING)
                .routingReason("DIGEST_PENDING")
                .notificationType(AlertNotificationDelivery.TYPE_ALERT_DIGEST)
                .payloadJson(JsonUtil.toJson(payload))
                .idempotencyKey(idempotencyKey)
                .windowStart(windowStart)
                .windowEnd(windowEnd)
                .createdAt(now)
                .updatedAt(now)
                .build();
        try {
            deliveryMapper.insert(digest);
        } catch (DuplicateKeyException ex) {
            AlertNotificationDelivery concurrent = findDigest(key, idempotencyKey);
            if (concurrent == null) {
                return AlertNotificationChannelClient.DeliveryAttempt.failed("DIGEST_CLAIM_CONFLICT");
            }
            return deliverPersisted(concurrent);
        }
        return deliverPersisted(digest);
    }

    private AlertNotificationChannelClient.DeliveryAttempt deliverPersisted(
            AlertNotificationDelivery digest) {
        if (AlertNotificationRoutingService.STATUS_DELIVERED.equals(digest.getDeliveryStatus())
                || AlertNotificationDispatcher.STATUS_DEAD_LETTER.equals(digest.getDeliveryStatus())) {
            return AlertNotificationChannelClient.DeliveryAttempt.skipped("DIGEST_ALREADY_DELIVERED");
        }
        if (RECIPIENT_SCOPE_CHANGED.equals(digest.getRoutingReason())) {
            return AlertNotificationChannelClient.DeliveryAttempt.skipped(
                    AlertNotificationRecipientAccess.RECIPIENT_SCOPE_CHANGED);
        }
        LocalDateTime now = nowUtc();
        if (!recipients.allows(digest)) {
            AlertNotificationChannelClient.DeliveryAttempt skipped =
                    AlertNotificationChannelClient.DeliveryAttempt.skipped(
                            AlertNotificationRecipientAccess.RECIPIENT_SCOPE_CHANGED);
            digest.setDeliveryStatus(skipped.status());
            digest.setRoutingReason("DIGEST_" + skipped.reason());
            digest.setDeliveredAt(null);
            digest.setUpdatedAt(now);
            deliveryMapper.updateById(digest);
            return skipped;
        }
        AlertNotificationChannelClient.DeliveryAttempt attempt = sendDigest(digest);
        int count = (digest.getAttemptCount() == null ? 0 : digest.getAttemptCount()) + 1;
        digest.setAttemptCount(count);
        int maxAttempts = Math.max(1, properties.getMaxAttempts());
        if (AlertNotificationRoutingService.STATUS_FAILED.equals(attempt.status()) && count >= maxAttempts) {
            digest.setDeliveryStatus(AlertNotificationDispatcher.STATUS_DEAD_LETTER);
            digest.setRoutingReason("DIGEST_MAX_ATTEMPTS_EXHAUSTED:" + attempt.reason());
            digest.setDeliveredAt(null);
        } else {
            digest.setDeliveryStatus(attempt.status());
            digest.setRoutingReason("DIGEST_" + attempt.reason());
            digest.setDeliveredAt(AlertNotificationRoutingService.STATUS_DELIVERED.equals(attempt.status()) ? now : null);
        }
        digest.setUpdatedAt(now);
        deliveryMapper.updateById(digest);
        return attempt;
    }

    private AlertNotificationChannelClient.DeliveryAttempt sendDigest(AlertNotificationDelivery digest) {
        Map<String, Object> payload = JsonUtil.fromJsonToMap(digest.getPayloadJson());
        if (payload.isEmpty()) {
            return AlertNotificationChannelClient.DeliveryAttempt.failed("DIGEST_PAYLOAD_INVALID");
        }
        return channelClient.sendPayload(AlertNotificationRoutingService.CHANNEL_EMAIL, payload,
                outboundIdempotencyKey(digest));
    }

    static String outboundIdempotencyKey(AlertNotificationDelivery digest) {
        String baseKey = digest.getIdempotencyKey() == null || digest.getIdempotencyKey().isBlank()
                ? "alert-digest:unknown"
                : digest.getIdempotencyKey().trim();
        if (digest.getTenantId() == null || digest.getUserId() == null) {
            return baseKey;
        }
        String suffix = ":t" + digest.getTenantId() + ":u" + digest.getUserId();
        return baseKey.endsWith(suffix) ? baseKey : baseKey + suffix;
    }

    private AlertNotificationDelivery findDigest(
            AlertNotificationDigestComposer.DigestRecipient key,
            String idempotencyKey) {
        QueryWrapper<AlertNotificationDelivery> wrapper = new QueryWrapper<>();
        wrapper.eq("tenant_id", key.tenantId())
                .eq("user_id", key.userId())
                .eq("channel", AlertNotificationRoutingService.CHANNEL_EMAIL)
                .eq("idempotency_key", idempotencyKey)
                .last("LIMIT 1");
        List<AlertNotificationDelivery> rows = deliveryMapper.selectList(wrapper);
        return rows == null || rows.isEmpty() ? null : rows.getFirst();
    }

    private LocalDateTime nowUtc() {
        LocalDateTime now = utcClock.get();
        return now == null ? DateTimeUtil.nowUtc() : now;
    }

    private int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(value, maximum));
    }

    private <T> List<T> safeList(List<T> value) {
        return value == null ? List.of() : value;
    }

    private record CandidateBatch(List<AlertNotificationDelivery> deliveries, boolean truncated) {
    }

    record DigestRunResult(int groups, int delivered, int failed, int skipped, String reason) {
    }
}
