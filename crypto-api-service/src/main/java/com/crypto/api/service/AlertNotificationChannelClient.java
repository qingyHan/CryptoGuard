package com.crypto.api.service;

import com.crypto.api.config.NotificationProperties;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Sends alert notifications to configured external channel endpoints.
 */
@Slf4j
@Component
public class AlertNotificationChannelClient {

    private final NotificationProperties properties;
    private final RestTemplate restTemplate;

    public AlertNotificationChannelClient(NotificationProperties properties, RestTemplateBuilder restTemplateBuilder) {
        this.properties = properties;
        long timeoutMs = Math.max(
                safeTimeout(properties.getWebhook().getTimeoutMs()),
                Math.max(
                        safeTimeout(properties.getEmail().getTimeoutMs()),
                        safeTimeout(properties.getTelegram().getTimeoutMs())));
        this.restTemplate = restTemplateBuilder
                .connectTimeout(Duration.ofMillis(timeoutMs))
                .readTimeout(Duration.ofMillis(timeoutMs))
                .build();
    }

    public DeliveryAttempt send(String channel, AlertRecord alertRecord, String username) {
        NotificationProperties.ExternalChannel config = properties.channel(channel);
        if (config == null || !config.isEnabled() || isBlank(config.getUrl())) {
            return DeliveryAttempt.skipped("CHANNEL_PENDING_CONFIGURATION");
        }

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.add("X-Crypto-Notification-Channel", channel);
        if (!isBlank(config.getSecret())) {
            headers.setBearerAuth(config.getSecret());
        }

        Map<String, Object> payload = buildPayload(channel, alertRecord, username);
        try {
            ResponseEntity<String> response = restTemplate.postForEntity(
                    config.getUrl(), new HttpEntity<>(payload, headers), String.class);
            if (response.getStatusCode().is2xxSuccessful()) {
                return DeliveryAttempt.delivered("EXTERNAL_DELIVERED");
            }
            return DeliveryAttempt.failed("EXTERNAL_DELIVERY_FAILED_" + response.getStatusCode().value());
        } catch (Exception ex) {
            log.warn("external alert notification failed: channel={}, alertId={}, reason={}",
                    channel, alertRecord == null ? null : alertRecord.getAlertId(), ex.getMessage());
            return DeliveryAttempt.failed("EXTERNAL_DELIVERY_FAILED");
        }
    }

    public boolean isConfigured(String channel) {
        NotificationProperties.ExternalChannel config = properties.channel(channel);
        return config != null && config.isEnabled() && !isBlank(config.getUrl());
    }

    public String configuredStatus(String channel) {
        return isConfigured(channel) ? "READY" : "PENDING_CONFIGURATION";
    }

    private Map<String, Object> buildPayload(String channel, AlertRecord alertRecord, String username) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("channel", channel);
        payload.put("tenantId", alertRecord == null ? null : alertRecord.getTenantId());
        payload.put("userId", alertRecord == null ? null : alertRecord.getUserId());
        payload.put("username", username);
        payload.put("alertRecordId", alertRecord == null ? null : alertRecord.getId());
        payload.put("alertId", alertRecord == null ? null : alertRecord.getAlertId());
        payload.put("symbol", alertRecord == null ? "" : alertRecord.getSymbol());
        payload.put("severity", alertRecord == null || alertRecord.getSeverity() == null
                ? "" : alertRecord.getSeverity().name());
        payload.put("alertType", alertRecord == null || alertRecord.getAlertType() == null
                ? "" : alertRecord.getAlertType().name());
        payload.put("message", alertRecord == null ? "" : alertRecord.getMessage());
        payload.put("triggerTime", alertRecord == null ? null : alertRecord.getTriggerTime());
        payload.put("sentAt", DateTimeUtil.nowUtc());
        if (AlertNotificationRoutingService.CHANNEL_TELEGRAM.equalsIgnoreCase(channel)) {
            payload.put("parseMode", "HTML");
            payload.put("text", telegramText(alertRecord, username));
        }
        return payload;
    }

    private String telegramText(AlertRecord alertRecord, String username) {
        String symbol = alertRecord == null ? "" : safeString(alertRecord.getSymbol());
        String severity = alertRecord == null || alertRecord.getSeverity() == null
                ? "" : alertRecord.getSeverity().name();
        String message = alertRecord == null ? "" : safeString(alertRecord.getMessage());
        return "[Crypto Alert] " + severity + " " + symbol
                + (username == null || username.isBlank() ? "" : " @" + username)
                + "\n" + message;
    }

    private long safeTimeout(long value) {
        return Math.max(500, Math.min(value <= 0 ? 3000 : value, 30000));
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private String safeString(String value) {
        return value == null ? "" : value;
    }

    public record DeliveryAttempt(String status, String reason) {

        public static DeliveryAttempt delivered(String reason) {
            return new DeliveryAttempt(AlertNotificationRoutingService.STATUS_DELIVERED, reason);
        }

        public static DeliveryAttempt failed(String reason) {
            return new DeliveryAttempt(AlertNotificationRoutingService.STATUS_FAILED, reason);
        }

        public static DeliveryAttempt skipped(String reason) {
            return new DeliveryAttempt(AlertNotificationRoutingService.STATUS_SKIPPED, reason);
        }
    }
}
