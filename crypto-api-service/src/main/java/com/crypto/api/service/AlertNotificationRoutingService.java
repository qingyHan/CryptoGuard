package com.crypto.api.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.crypto.api.entity.AlertNotificationDelivery;
import com.crypto.api.entity.AlertNotificationRule;
import com.crypto.api.entity.User;
import com.crypto.api.entity.UserSymbolPreference;
import com.crypto.api.repository.AlertNotificationDeliveryMapper;
import com.crypto.api.repository.AlertNotificationRuleMapper;
import com.crypto.api.repository.UserMapper;
import com.crypto.api.repository.UserSymbolPreferenceMapper;
import com.crypto.api.port.outbound.RealtimeEventPublisher;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.JsonUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Routes alert events to user notification channels and records delivery status.
 */
@Slf4j
@Service
public class AlertNotificationRoutingService {

    public static final String CHANNEL_IN_APP_WEBSOCKET = "IN_APP_WEBSOCKET";
    public static final String CHANNEL_WEBHOOK = "WEBHOOK";
    public static final String CHANNEL_EMAIL = "EMAIL";
    public static final String CHANNEL_TELEGRAM = "TELEGRAM";
    public static final String STATUS_DELIVERED = "DELIVERED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_SKIPPED = "SKIPPED";
    public static final String STATUS_READ = "READ";
    private static final List<String> EXTERNAL_CHANNELS = List.of(CHANNEL_WEBHOOK, CHANNEL_EMAIL, CHANNEL_TELEGRAM);
    private static final int QUIET_HOUR_START_UTC = 22;
    private static final int QUIET_HOUR_END_UTC = 7;
    private static final int FATIGUE_THRESHOLD = 3;

    private final AlertNotificationDeliveryMapper deliveryMapper;
    private final AlertNotificationRuleMapper ruleMapper;
    private final UserSymbolPreferenceMapper symbolPreferenceMapper;
    private final UserMapper userMapper;
    private final RealtimeEventPublisher webSocketPushService;
    private final AlertNotificationChannelClient externalChannelClient;
    private final Supplier<LocalDateTime> utcClock;

    @Autowired
    public AlertNotificationRoutingService(
            AlertNotificationDeliveryMapper deliveryMapper,
            AlertNotificationRuleMapper ruleMapper,
            UserSymbolPreferenceMapper symbolPreferenceMapper,
            UserMapper userMapper,
            RealtimeEventPublisher webSocketPushService,
            AlertNotificationChannelClient externalChannelClient) {
        this(deliveryMapper, ruleMapper, symbolPreferenceMapper, userMapper, webSocketPushService,
                externalChannelClient, DateTimeUtil::nowUtc);
    }

    AlertNotificationRoutingService(
            AlertNotificationDeliveryMapper deliveryMapper,
            UserSymbolPreferenceMapper symbolPreferenceMapper,
            UserMapper userMapper,
            RealtimeEventPublisher webSocketPushService,
            AlertNotificationChannelClient externalChannelClient) {
        this(deliveryMapper, null, symbolPreferenceMapper, userMapper, webSocketPushService,
                externalChannelClient, DateTimeUtil::nowUtc);
    }

    AlertNotificationRoutingService(
            AlertNotificationDeliveryMapper deliveryMapper,
            UserSymbolPreferenceMapper symbolPreferenceMapper,
            UserMapper userMapper,
            RealtimeEventPublisher webSocketPushService,
            AlertNotificationChannelClient externalChannelClient,
            Supplier<LocalDateTime> utcClock) {
        this(deliveryMapper, null, symbolPreferenceMapper, userMapper, webSocketPushService,
                externalChannelClient, utcClock);
    }

    AlertNotificationRoutingService(
            AlertNotificationDeliveryMapper deliveryMapper,
            AlertNotificationRuleMapper ruleMapper,
            UserSymbolPreferenceMapper symbolPreferenceMapper,
            UserMapper userMapper,
            RealtimeEventPublisher webSocketPushService,
            AlertNotificationChannelClient externalChannelClient,
            Supplier<LocalDateTime> utcClock) {
        this.deliveryMapper = deliveryMapper;
        this.ruleMapper = ruleMapper;
        this.symbolPreferenceMapper = symbolPreferenceMapper;
        this.userMapper = userMapper;
        this.webSocketPushService = webSocketPushService;
        this.externalChannelClient = externalChannelClient;
        this.utcClock = utcClock == null ? DateTimeUtil::nowUtc : utcClock;
    }

    public AlertNotificationRoutingResult routeAlert(AlertRecord alertRecord) {
        if (alertRecord == null) {
            return new AlertNotificationRoutingResult(0, 0, 0, "INVALID_ALERT");
        }
        String routingChannel = safeString(alertRecord.getRoutingChannel(), "realtime");
        if ("suppressed".equalsIgnoreCase(routingChannel)) {
            persistDelivery(alertRecord, null, null, CHANNEL_IN_APP_WEBSOCKET, STATUS_SKIPPED, "SUPPRESSED_BY_DEDUP");
            return new AlertNotificationRoutingResult(0, 0, 1, "SUPPRESSED_BY_DEDUP");
        }

        List<UserRouteTarget> targets = resolveTargets(alertRecord);
        if (targets.isEmpty()) {
            persistDelivery(alertRecord, null, null, CHANNEL_IN_APP_WEBSOCKET, STATUS_SKIPPED, "NO_SUBSCRIBERS");
            return new AlertNotificationRoutingResult(0, 0, 1, "NO_SUBSCRIBERS");
        }

        int delivered = 0;
        int failed = 0;
        int skipped = 0;
        String routingReason = alertRecord.getUserId() == null ? "SYMBOL_SUBSCRIPTION" : "DIRECT_USER";
        Map<String, Object> payload = buildNotificationPayload(alertRecord);
        for (UserRouteTarget target : targets) {
            boolean pushed = webSocketPushService.pushToUser(target.username(), payload);
            if (pushed) {
                delivered++;
                persistDelivery(alertRecord, target.userId(), target.username(),
                        CHANNEL_IN_APP_WEBSOCKET, STATUS_DELIVERED, routingReason);
            } else {
                failed++;
                persistDelivery(alertRecord, target.userId(), target.username(),
                        CHANNEL_IN_APP_WEBSOCKET, STATUS_FAILED, "WEBSOCKET_PUSH_FAILED");
            }
            if (requiresExternalChannelAudit(alertRecord)) {
                ChannelRouteCounts externalCounts = routeExternalChannels(alertRecord, target);
                delivered += externalCounts.delivered();
                failed += externalCounts.failed();
                skipped += externalCounts.skipped();
            }
        }
        log.debug("alert notification routed: alertId={}, delivered={}, failed={}, skipped={}",
                alertRecord.getAlertId(), delivered, failed, skipped);
        return new AlertNotificationRoutingResult(delivered, failed, skipped, routingReason);
    }

    public Map<String, Object> getNotificationOverview(Long tenantId, Long userId, int limit) {
        int safeLimit = Math.max(5, Math.min(limit, 100));
        List<AlertNotificationDelivery> deliveries = listDeliveries(tenantId, userId, safeLimit);
        List<String> subscriptions = listSubscribedSymbols(tenantId, userId);

        long delivered = deliveries.stream().filter(row -> STATUS_DELIVERED.equals(row.getDeliveryStatus())).count();
        long failed = deliveries.stream().filter(row -> STATUS_FAILED.equals(row.getDeliveryStatus())).count();
        long skipped = deliveries.stream().filter(row -> STATUS_SKIPPED.equals(row.getDeliveryStatus())).count();
        long unread = deliveries.stream().filter(row -> STATUS_DELIVERED.equals(row.getDeliveryStatus())).count();

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("recentDelivered", delivered);
        summary.put("recentFailed", failed);
        summary.put("recentSkipped", skipped);
        summary.put("unreadNotifications", unread);
        summary.put("recentTotal", deliveries.size());
        summary.put("retryBacklog", countRetryableExternalFailures(deliveries));
        summary.put("externalAuditSkipped", countExternalAuditSkipped(deliveries));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("subscriptions", subscriptions);
        payload.put("channels", List.of(
                buildChannelStatus(CHANNEL_IN_APP_WEBSOCKET, true, "READY"),
                buildChannelStatus(CHANNEL_WEBHOOK,
                        externalChannelClient.isConfigured(CHANNEL_WEBHOOK),
                        externalChannelStatus(CHANNEL_WEBHOOK)),
                buildChannelStatus(CHANNEL_EMAIL,
                        externalChannelClient.isConfigured(CHANNEL_EMAIL),
                        externalChannelStatus(CHANNEL_EMAIL)),
                buildChannelStatus(CHANNEL_TELEGRAM,
                        externalChannelClient.isConfigured(CHANNEL_TELEGRAM),
                        externalChannelStatus(CHANNEL_TELEGRAM))));
        payload.put("summary", summary);
        payload.put("rules", listNotificationRules(tenantId, userId));
        payload.put("quietHours", buildQuietHoursState());
        payload.put("fatigue", buildFatigueSummary(deliveries));
        payload.put("deliveries", deliveries);
        payload.put("updatedAt", nowUtc());
        return payload;
    }

    public List<AlertNotificationDelivery> listDeliveries(Long tenantId, Long userId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        QueryWrapper<AlertNotificationDelivery> wrapper = new QueryWrapper<>();
        if (tenantId != null) {
            wrapper.eq("tenant_id", tenantId);
        }
        if (userId != null) {
            wrapper.and(qw -> qw.eq("user_id", userId).or().isNull("user_id"));
        }
        wrapper.orderByDesc("created_at", "id").last("LIMIT " + safeLimit);
        return deliveryMapper.selectList(wrapper);
    }

    @Transactional
    public boolean markDeliveryRead(Long tenantId, Long userId, Long deliveryId) {
        if (deliveryId == null || deliveryId <= 0 || userId == null) {
            return false;
        }
        LocalDateTime now = nowUtc();
        UpdateWrapper<AlertNotificationDelivery> wrapper = new UpdateWrapper<>();
        wrapper.eq("id", deliveryId)
                .eq("user_id", userId)
                .set("delivery_status", STATUS_READ)
                .set("read_at", now)
                .set("updated_at", now);
        if (tenantId != null) {
            wrapper.eq("tenant_id", tenantId);
        }
        return deliveryMapper.update(null, wrapper) > 0;
    }

    public Map<String, Object> retryFailedDeliveries(Long tenantId, Long userId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        QueryWrapper<AlertNotificationDelivery> wrapper = new QueryWrapper<>();
        wrapper.eq("notification_type", AlertNotificationDelivery.TYPE_ALERT)
                .eq("delivery_status", STATUS_FAILED)
                .in("channel", EXTERNAL_CHANNELS)
                .orderByAsc("created_at", "id")
                .last("LIMIT " + safeLimit);
        if (tenantId != null) {
            wrapper.eq("tenant_id", tenantId);
        }
        if (userId != null) {
            wrapper.eq("user_id", userId);
        }
        List<AlertNotificationDelivery> candidates = deliveryMapper.selectList(wrapper);
        int delivered = 0;
        int failed = 0;
        int skipped = 0;
        for (AlertNotificationDelivery candidate : candidates) {
            AlertNotificationChannelClient.DeliveryAttempt attempt = retryExternalDelivery(candidate);
            if (STATUS_DELIVERED.equals(attempt.status())) {
                delivered++;
            } else if (STATUS_FAILED.equals(attempt.status())) {
                failed++;
            } else {
                skipped++;
            }
            updateRetryCandidate(candidate, attempt);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("scanned", candidates.size());
        result.put("delivered", delivered);
        result.put("failed", failed);
        result.put("skipped", skipped);
        result.put("retriedAt", nowUtc());
        return result;
    }

    public List<AlertNotificationRule> listNotificationRules(Long tenantId, Long userId) {
        if (ruleMapper == null) {
            return List.of();
        }
        QueryWrapper<AlertNotificationRule> wrapper = new QueryWrapper<>();
        if (tenantId != null) {
            wrapper.eq("tenant_id", tenantId);
        }
        if (userId != null) {
            wrapper.and(qw -> qw.isNull("user_id").or().eq("user_id", userId));
        }
        wrapper.orderByAsc("user_id", "id");
        return ruleMapper.selectList(wrapper);
    }

    @Transactional
    public AlertNotificationRule saveNotificationRule(Long tenantId, Long userId, Map<String, Object> request) {
        if (ruleMapper == null) {
            throw new IllegalStateException("alert notification rule mapper is unavailable");
        }
        Map<String, Object> safeRequest = request == null ? Map.of() : request;
        LocalDateTime now = nowUtc();
        Long id = parseLong(safeRequest.get("id"));
        AlertNotificationRule rule = AlertNotificationRule.builder()
                .id(id)
                .tenantId(tenantId == null ? 1L : tenantId)
                .userId(userId)
                .name(safeString(safeRequest.get("name"), "default-" + safeString(safeRequest.get("channel"), CHANNEL_WEBHOOK)))
                .symbolPattern(safeString(safeRequest.get("symbolPattern"), "*"))
                .severityMin(normalizeSeverity(safeString(safeRequest.get("severityMin"), AlertSeverity.HIGH.name())))
                .channel(normalizeExternalChannel(safeString(safeRequest.get("channel"), CHANNEL_WEBHOOK)))
                .enabled(parseBoolean(safeRequest.get("enabled"), true))
                .quietHoursMuted(parseBoolean(safeRequest.get("quietHoursMuted"), true))
                .maxPerHour(Math.max(1, Math.min(parseInt(safeRequest.get("maxPerHour"), 60), 1000)))
                .routingReason(safeString(safeRequest.get("routingReason"), "RULE_MATCHED"))
                .createdAt(now)
                .updatedAt(now)
                .build();
        if (rule.getId() == null) {
            ruleMapper.insert(rule);
        } else {
            UpdateWrapper<AlertNotificationRule> wrapper = new UpdateWrapper<>();
            wrapper.eq("id", rule.getId())
                    .eq("tenant_id", rule.getTenantId());
            if (rule.getUserId() == null) {
                wrapper.isNull("user_id");
            } else {
                wrapper.eq("user_id", rule.getUserId());
            }
            int updated = ruleMapper.update(rule, wrapper);
            if (updated <= 0) {
                throw new AccessDeniedException("Notification rule is not accessible");
            }
        }
        return rule;
    }

    @Transactional
    public boolean deleteNotificationRule(Long tenantId, Long userId, Long ruleId) {
        if (ruleMapper == null || ruleId == null || ruleId <= 0) {
            return false;
        }
        QueryWrapper<AlertNotificationRule> wrapper = new QueryWrapper<>();
        wrapper.eq("id", ruleId);
        if (tenantId != null) {
            wrapper.eq("tenant_id", tenantId);
        }
        if (userId != null) {
            wrapper.eq("user_id", userId);
        }
        return ruleMapper.delete(wrapper) > 0;
    }

    private List<UserRouteTarget> resolveTargets(AlertRecord alertRecord) {
        Long tenantId = alertRecord.getTenantId() == null ? 1L : alertRecord.getTenantId();
        if (alertRecord.getUserId() != null) {
            User user = userMapper.selectById(alertRecord.getUserId());
            if (!isEligibleUser(user, tenantId)) {
                return List.of();
            }
            return List.of(new UserRouteTarget(user.getId(), user.getUsername()));
        }

        String symbol = safeString(alertRecord.getSymbol(), "");
        if (symbol.isBlank()) {
            return List.of();
        }

        QueryWrapper<UserSymbolPreference> wrapper = new QueryWrapper<>();
        wrapper.eq("tenant_id", tenantId)
                .eq("symbol", symbol)
                .orderByAsc("user_id");
        List<UserSymbolPreference> preferences = symbolPreferenceMapper.selectList(wrapper);
        if (preferences == null || preferences.isEmpty()) {
            return List.of();
        }

        LinkedHashSet<Long> userIds = preferences.stream()
                .map(UserSymbolPreference::getUserId)
                .filter(Objects::nonNull)
                .collect(LinkedHashSet::new, LinkedHashSet::add, LinkedHashSet::addAll);

        List<User> users = userMapper.selectBatchIds(userIds);
        if (users == null || users.isEmpty()) {
            return List.of();
        }
        Map<Long, User> usersById = users.stream()
                .filter(Objects::nonNull)
                .collect(Collectors.toMap(
                        User::getId,
                        Function.identity(),
                        (left, right) -> left,
                        LinkedHashMap::new));

        return userIds.stream()
                .map(usersById::get)
                .filter(user -> isEligibleUser(user, tenantId))
                .map(user -> new UserRouteTarget(user.getId(), user.getUsername()))
                .toList();
    }

    private boolean isEligibleUser(User user, Long tenantId) {
        if (user == null || user.getUsername() == null || user.getUsername().isBlank()) {
            return false;
        }
        if (!Objects.equals(tenantId, user.getTenantId())) {
            return false;
        }
        return user.getStatus() == null || user.getStatus() == 1;
    }

    private List<String> listSubscribedSymbols(Long tenantId, Long userId) {
        if (userId == null) {
            return List.of();
        }
        QueryWrapper<UserSymbolPreference> wrapper = new QueryWrapper<>();
        if (tenantId != null) {
            wrapper.eq("tenant_id", tenantId);
        }
        wrapper.eq("user_id", userId)
                .orderByAsc("sort_order", "id");
        return symbolPreferenceMapper.selectList(wrapper).stream()
                .map(UserSymbolPreference::getSymbol)
                .toList();
    }

    private Map<String, Object> buildNotificationPayload(AlertRecord alertRecord) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "ALERT");
        payload.put("channel", CHANNEL_IN_APP_WEBSOCKET);
        payload.put("alertRecordId", alertRecord.getId());
        payload.put("alertId", alertRecord.getAlertId());
        payload.put("symbol", alertRecord.getSymbol());
        payload.put("alertType", alertRecord.getAlertType() == null ? "" : alertRecord.getAlertType().name());
        payload.put("severity", alertRecord.getSeverity() == null ? "" : alertRecord.getSeverity().name());
        payload.put("routingChannel", safeString(alertRecord.getRoutingChannel(), "realtime"));
        payload.put("message", safeString(alertRecord.getMessage(), ""));
        payload.put("triggerTime", alertRecord.getTriggerTime());
        payload.put("deliveredAt", nowUtc());
        return payload;
    }

    private boolean requiresExternalChannelAudit(AlertRecord alertRecord) {
        return alertRecord.getSeverity() == AlertSeverity.CRITICAL;
    }

    private ChannelRouteCounts routeExternalChannels(AlertRecord alertRecord, UserRouteTarget target) {
        ChannelRouteCounts counts = new ChannelRouteCounts(0, 0, 0);
        for (String channel : resolveExternalChannels(alertRecord, target)) {
            counts = counts.plus(persistExternalChannel(alertRecord, target, channel));
        }
        return counts;
    }

    private ChannelRouteCounts persistExternalChannel(AlertRecord alertRecord, UserRouteTarget target, String channel) {
        Map<String, Object> payload = externalChannelClient.preparePayload(channel, alertRecord, target.username());
        AlertNotificationChannelClient.DeliveryAttempt attempt = attemptExternalDelivery(
                channel, alertRecord, target.username(), payload);
        persistDelivery(
                alertRecord,
                target.userId(),
                target.username(),
                channel,
                attempt.status(),
                attempt.reason(),
                payload);
        return ChannelRouteCounts.from(attempt.status());
    }

    private AlertNotificationChannelClient.DeliveryAttempt attemptExternalDelivery(
            String channel,
            AlertRecord alertRecord,
            String username) {
        return attemptExternalDelivery(
                channel,
                alertRecord,
                username,
                externalChannelClient.preparePayload(channel, alertRecord, username));
    }

    private AlertNotificationChannelClient.DeliveryAttempt attemptExternalDelivery(
            String channel,
            AlertRecord alertRecord,
            String username,
            Map<String, Object> payload) {
        if (isQuietHoursActive(nowUtc())) {
            return AlertNotificationChannelClient.DeliveryAttempt.skipped("QUIET_HOURS");
        }
        return externalChannelClient.sendPayload(channel, payload, alertRecord == null ? null : alertRecord.getAlertId());
    }

    private AlertNotificationChannelClient.DeliveryAttempt retryExternalDelivery(
            AlertNotificationDelivery delivery) {
        if (isQuietHoursActive(nowUtc())) {
            return AlertNotificationChannelClient.DeliveryAttempt.skipped("QUIET_HOURS");
        }
        Map<String, Object> persistedPayload = JsonUtil.fromJsonToMap(delivery.getPayloadJson());
        if (!persistedPayload.isEmpty()) {
            return externalChannelClient.sendPayload(
                    delivery.getChannel(), persistedPayload, delivery.getAlertId());
        }
        return externalChannelClient.send(
                delivery.getChannel(), toAlertRecord(delivery), delivery.getUsername());
    }

    private List<String> resolveExternalChannels(AlertRecord alertRecord, UserRouteTarget target) {
        if (ruleMapper == null || alertRecord == null || target == null) {
            return EXTERNAL_CHANNELS;
        }
        Long tenantId = alertRecord.getTenantId() == null ? 1L : alertRecord.getTenantId();
        QueryWrapper<AlertNotificationRule> wrapper = new QueryWrapper<>();
        wrapper.eq("tenant_id", tenantId)
                .eq("enabled", true)
                .and(qw -> qw.isNull("user_id").or().eq("user_id", target.userId()))
                .orderByDesc("user_id")
                .orderByAsc("id");
        List<AlertNotificationRule> rules = ruleMapper.selectList(wrapper);
        if (rules == null || rules.isEmpty()) {
            return EXTERNAL_CHANNELS;
        }
        LinkedHashSet<String> channels = new LinkedHashSet<>();
        for (AlertNotificationRule rule : rules) {
            if (matchesRule(alertRecord, rule)) {
                channels.add(normalizeExternalChannel(rule.getChannel()));
            }
        }
        return channels.stream().toList();
    }

    private boolean matchesRule(AlertRecord alertRecord, AlertNotificationRule rule) {
        if (rule == null || !Boolean.TRUE.equals(rule.getEnabled())) {
            return false;
        }
        String channel = normalizeExternalChannel(rule.getChannel());
        if (!EXTERNAL_CHANNELS.contains(channel)) {
            return false;
        }
        if (!matchesSymbol(rule.getSymbolPattern(), alertRecord.getSymbol())) {
            return false;
        }
        AlertSeverity alertSeverity = alertRecord.getSeverity() == null ? AlertSeverity.HIGH : alertRecord.getSeverity();
        AlertSeverity minimumSeverity = parseSeverity(rule.getSeverityMin());
        return alertSeverity.getLevel() >= minimumSeverity.getLevel();
    }

    private boolean matchesSymbol(String pattern, String symbol) {
        String normalizedPattern = safeString(pattern, "*").trim().toUpperCase();
        String normalizedSymbol = safeString(symbol, "").trim().toUpperCase();
        if ("*".equals(normalizedPattern)) {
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

    private Map<String, Object> buildChannelStatus(String channel, boolean enabled, String status) {
        Map<String, Object> channelStatus = new LinkedHashMap<>();
        channelStatus.put("channel", channel);
        channelStatus.put("enabled", enabled);
        channelStatus.put("status", status);
        return channelStatus;
    }

    private String externalChannelStatus(String channel) {
        if (!externalChannelClient.isConfigured(channel)) {
            return externalChannelClient.configuredStatus(channel);
        }
        return isQuietHoursActive(nowUtc()) ? "QUIET_HOURS" : "READY";
    }

    private Map<String, Object> buildQuietHoursState() {
        LocalDateTime now = nowUtc();
        Map<String, Object> quietHours = new LinkedHashMap<>();
        quietHours.put("enabled", true);
        quietHours.put("startHourUtc", QUIET_HOUR_START_UTC);
        quietHours.put("endHourUtc", QUIET_HOUR_END_UTC);
        quietHours.put("active", isQuietHoursActive(now));
        quietHours.put("evaluatedAt", now);
        return quietHours;
    }

    private boolean isQuietHoursActive(LocalDateTime now) {
        int hour = now.getHour();
        return hour >= QUIET_HOUR_START_UTC || hour < QUIET_HOUR_END_UTC;
    }

    private Map<String, Object> buildFatigueSummary(List<AlertNotificationDelivery> deliveries) {
        Map<String, Long> symbolCounts = new LinkedHashMap<>();
        for (AlertNotificationDelivery delivery : deliveries) {
            String symbol = safeString(delivery.getSymbol(), "");
            if (!symbol.isBlank()) {
                symbolCounts.merge(symbol, 1L, Long::sum);
            }
        }

        List<Map<String, Object>> topSymbols = symbolCounts.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .limit(5)
                .map(entry -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("symbol", entry.getKey());
                    item.put("recentCount", entry.getValue());
                    item.put("fatigued", entry.getValue() >= FATIGUE_THRESHOLD);
                    return item;
                })
                .toList();
        List<String> fatiguedSymbols = topSymbols.stream()
                .filter(item -> Boolean.TRUE.equals(item.get("fatigued")))
                .map(item -> String.valueOf(item.get("symbol")))
                .toList();

        Map<String, Object> fatigue = new LinkedHashMap<>();
        fatigue.put("threshold", FATIGUE_THRESHOLD);
        fatigue.put("fatiguedSymbols", fatiguedSymbols);
        fatigue.put("topSymbols", topSymbols);
        return fatigue;
    }

    private long countExternalAuditSkipped(List<AlertNotificationDelivery> deliveries) {
        return deliveries.stream()
                .filter(delivery -> STATUS_SKIPPED.equals(delivery.getDeliveryStatus()))
                .filter(delivery -> EXTERNAL_CHANNELS.contains(delivery.getChannel()))
                .count();
    }

    private long countRetryableExternalFailures(List<AlertNotificationDelivery> deliveries) {
        return deliveries.stream()
                .filter(delivery -> STATUS_FAILED.equals(delivery.getDeliveryStatus()))
                .filter(delivery -> EXTERNAL_CHANNELS.contains(delivery.getChannel()))
                .count();
    }

    private void updateRetryCandidate(
            AlertNotificationDelivery delivery,
            AlertNotificationChannelClient.DeliveryAttempt attempt) {
        LocalDateTime now = nowUtc();
        delivery.setDeliveryStatus(attempt.status());
        delivery.setRoutingReason("RETRY_" + attempt.reason());
        delivery.setDeliveredAt(STATUS_DELIVERED.equals(attempt.status()) ? now : null);
        delivery.setUpdatedAt(now);
        deliveryMapper.updateById(delivery);
    }

    private AlertRecord toAlertRecord(AlertNotificationDelivery delivery) {
        return AlertRecord.builder()
                .id(delivery.getAlertRecordId())
                .tenantId(delivery.getTenantId())
                .userId(delivery.getUserId())
                .alertId(delivery.getAlertId())
                .symbol(delivery.getSymbol())
                .severity(parseSeverity(delivery.getSeverity()))
                .message("retry external alert notification")
                .triggerTime(delivery.getCreatedAt())
                .build();
    }

    private AlertSeverity parseSeverity(String severity) {
        if (severity == null || severity.isBlank()) {
            return AlertSeverity.HIGH;
        }
        try {
            return AlertSeverity.valueOf(severity);
        } catch (Exception ex) {
            return AlertSeverity.HIGH;
        }
    }

    private String normalizeSeverity(String severity) {
        return parseSeverity(severity).name();
    }

    private String normalizeExternalChannel(String channel) {
        String normalized = safeString(channel, CHANNEL_WEBHOOK).trim().toUpperCase();
        return EXTERNAL_CHANNELS.contains(normalized) ? normalized : CHANNEL_WEBHOOK;
    }

    private Long parseLong(Object value) {
        if (value == null || String.valueOf(value).isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private int parseInt(Object value, int fallback) {
        if (value == null || String.valueOf(value).isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private boolean parseBoolean(Object value, boolean fallback) {
        if (value == null || String.valueOf(value).isBlank()) {
            return fallback;
        }
        if (value instanceof Boolean boolValue) {
            return boolValue;
        }
        return Boolean.parseBoolean(String.valueOf(value));
    }

    private void persistDelivery(
            AlertRecord alertRecord,
            Long userId,
            String username,
            String channel,
            String status,
            String reason) {
        persistDelivery(alertRecord, userId, username, channel, status, reason, null);
    }

    private void persistDelivery(
            AlertRecord alertRecord,
            Long userId,
            String username,
            String channel,
            String status,
            String reason,
            Map<String, Object> payload) {
        LocalDateTime now = nowUtc();
        AlertNotificationDelivery delivery = AlertNotificationDelivery.builder()
                .tenantId(alertRecord.getTenantId() == null ? 1L : alertRecord.getTenantId())
                .userId(userId)
                .username(username)
                .alertRecordId(alertRecord.getId())
                .alertId(alertRecord.getAlertId())
                .symbol(alertRecord.getSymbol())
                .severity(alertRecord.getSeverity() == null ? "" : alertRecord.getSeverity().name())
                .channel(channel)
                .deliveryStatus(status)
                .routingReason(reason)
                .notificationType(AlertNotificationDelivery.TYPE_ALERT)
                .payloadJson(payload == null || payload.isEmpty() ? null : JsonUtil.toJson(payload))
                .deliveredAt(STATUS_DELIVERED.equals(status) ? now : null)
                .createdAt(now)
                .updatedAt(now)
                .build();
        deliveryMapper.insert(delivery);
    }

    private String safeString(Object value, String fallback) {
        if (value == null || String.valueOf(value).isBlank()) {
            return fallback;
        }
        return String.valueOf(value);
    }

    private LocalDateTime nowUtc() {
        LocalDateTime now = utcClock.get();
        return now == null ? DateTimeUtil.nowUtc() : now;
    }

    private record UserRouteTarget(Long userId, String username) {
    }

    private record ChannelRouteCounts(int delivered, int failed, int skipped) {
        static ChannelRouteCounts from(String status) {
            if (STATUS_DELIVERED.equals(status)) {
                return new ChannelRouteCounts(1, 0, 0);
            }
            if (STATUS_FAILED.equals(status)) {
                return new ChannelRouteCounts(0, 1, 0);
            }
            return new ChannelRouteCounts(0, 0, 1);
        }

        ChannelRouteCounts plus(ChannelRouteCounts other) {
            return new ChannelRouteCounts(
                    delivered + other.delivered,
                    failed + other.failed,
                    skipped + other.skipped);
        }
    }

    public record AlertNotificationRoutingResult(
            int deliveredCount,
            int failedCount,
            int skippedCount,
            String reason
    ) {
    }
}
