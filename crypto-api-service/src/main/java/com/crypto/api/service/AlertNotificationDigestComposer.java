package com.crypto.api.service;

import com.crypto.api.entity.AlertNotificationDelivery;
import com.crypto.api.entity.AlertNotificationRule;
import com.crypto.common.enums.AlertSeverity;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 告警摘要的纯内存规则匹配、去重和载荷组装器。
 */
final class AlertNotificationDigestComposer {

    static final int SAMPLE_LIMIT = 20;

    private AlertNotificationDigestComposer() {
    }

    static List<AlertNotificationDelivery> deduplicate(List<AlertNotificationDelivery> deliveries) {
        Map<String, AlertNotificationDelivery> unique = new LinkedHashMap<>();
        for (AlertNotificationDelivery delivery : deliveries) {
            String identity = delivery.getAlertId() == null || delivery.getAlertId().isBlank()
                    ? "row:" + delivery.getId()
                    : delivery.getAlertId();
            unique.putIfAbsent(delivery.getTenantId() + ":" + delivery.getUserId() + ":" + identity, delivery);
        }
        return new ArrayList<>(unique.values());
    }

    static boolean matchesAnyEmailRule(
            AlertNotificationDelivery delivery,
            List<AlertNotificationRule> rules) {
        return rules.stream().anyMatch(rule ->
                Objects.equals(delivery.getTenantId(), rule.getTenantId())
                        && (rule.getUserId() == null || Objects.equals(delivery.getUserId(), rule.getUserId()))
                        && matchesSymbol(rule.getSymbolPattern(), delivery.getSymbol())
                        && normalizeSeverity(delivery.getSeverity()).getLevel()
                        >= normalizeSeverity(rule.getSeverityMin()).getLevel());
    }

    static AlertSeverity highestSeverity(List<AlertNotificationDelivery> deliveries) {
        return deliveries.stream()
                .map(row -> normalizeSeverity(row.getSeverity()))
                .max(Comparator.comparingInt(AlertSeverity::getLevel))
                .orElse(AlertSeverity.LOW);
    }

    static Map<String, Object> buildPayload(
            DigestRecipient recipient,
            List<AlertNotificationDelivery> deliveries,
            LocalDateTime windowStart,
            LocalDateTime windowEnd,
            String idempotencyKey,
            boolean candidateWindowTruncated,
            int topSymbolLimit,
            LocalDateTime sentAt) {
        Map<String, Long> severityCounts = deliveries.stream()
                .collect(Collectors.groupingBy(
                        row -> normalizeSeverity(row.getSeverity()).name(),
                        LinkedHashMap::new,
                        Collectors.counting()));
        Map<String, Long> symbolCounts = deliveries.stream()
                .filter(row -> row.getSymbol() != null && !row.getSymbol().isBlank())
                .collect(Collectors.groupingBy(
                        AlertNotificationDelivery::getSymbol,
                        LinkedHashMap::new,
                        Collectors.counting()));
        List<Map<String, Object>> topSymbols = symbolCounts.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed()
                        .thenComparing(Map.Entry.comparingByKey()))
                .limit(topSymbolLimit)
                .map(entry -> Map.<String, Object>of("symbol", entry.getKey(), "count", entry.getValue()))
                .toList();
        List<Map<String, Object>> samples = deliveries.stream()
                .sorted(Comparator.comparing(
                        AlertNotificationDelivery::getCreatedAt,
                        Comparator.nullsLast(Comparator.naturalOrder())))
                .limit(SAMPLE_LIMIT)
                .map(AlertNotificationDigestComposer::toSample)
                .toList();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", AlertNotificationDelivery.TYPE_ALERT_DIGEST);
        payload.put("channel", AlertNotificationRoutingService.CHANNEL_EMAIL);
        payload.put("idempotencyKey", idempotencyKey);
        payload.put("tenantId", recipient.tenantId());
        payload.put("userId", recipient.userId());
        payload.put("username", recipient.username());
        payload.put("windowStart", windowStart);
        payload.put("windowEnd", windowEnd);
        payload.put("alertCount", deliveries.size());
        payload.put("severityCounts", severityCounts);
        payload.put("topSymbols", topSymbols);
        payload.put("samples", samples);
        payload.put("sampleTruncated", deliveries.size() > SAMPLE_LIMIT);
        payload.put("candidateWindowTruncated", candidateWindowTruncated);
        payload.put("sentAt", sentAt);
        return payload;
    }

    private static Map<String, Object> toSample(AlertNotificationDelivery row) {
        Map<String, Object> sample = new LinkedHashMap<>();
        sample.put("alertId", safeString(row.getAlertId()));
        sample.put("symbol", safeString(row.getSymbol()));
        sample.put("severity", normalizeSeverity(row.getSeverity()).name());
        sample.put("occurredAt", row.getCreatedAt());
        return sample;
    }

    private static boolean matchesSymbol(String pattern, String symbol) {
        String normalizedPattern = safeString(pattern).trim().toUpperCase(Locale.ROOT);
        String normalizedSymbol = safeString(symbol).trim().toUpperCase(Locale.ROOT);
        if (normalizedPattern.isEmpty() || "*".equals(normalizedPattern)) {
            return true;
        }
        if (normalizedPattern.endsWith("*")) {
            return normalizedSymbol.startsWith(normalizedPattern.substring(0, normalizedPattern.length() - 1));
        }
        if (normalizedPattern.startsWith("*")) {
            return normalizedSymbol.endsWith(normalizedPattern.substring(1));
        }
        return normalizedPattern.equals(normalizedSymbol);
    }

    private static AlertSeverity normalizeSeverity(String value) {
        try {
            return AlertSeverity.valueOf(safeString(value).toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return AlertSeverity.LOW;
        }
    }

    private static String safeString(String value) {
        return value == null ? "" : value;
    }

    record DigestRecipient(Long tenantId, Long userId, String username) {
    }
}
