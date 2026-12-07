package com.crypto.api.service;

import com.crypto.api.config.NotificationProperties;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.restclient.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 向已配置的外部渠道发送告警。
 *
 * <p>Webhook 与邮件使用通用 JSON 提供方契约；Telegram 使用原生 Bot API 契约。
 * 每个渠道拥有独立的连接与读取超时，避免一个渠道的配置改变其他渠道行为。</p>
 */
@Slf4j
@Component
public class AlertNotificationChannelClient {

    private final NotificationProperties properties;
    private final Map<String, RestTemplate> channelClients;

    public AlertNotificationChannelClient(NotificationProperties properties, RestTemplateBuilder restTemplateBuilder) {
        this.properties = properties;
        this.channelClients = Map.of(
                AlertNotificationRoutingService.CHANNEL_WEBHOOK,
                buildClient(restTemplateBuilder, properties.getWebhook()),
                AlertNotificationRoutingService.CHANNEL_EMAIL,
                buildClient(restTemplateBuilder, properties.getEmail()),
                AlertNotificationRoutingService.CHANNEL_TELEGRAM,
                buildClient(restTemplateBuilder, properties.getTelegram()));
    }

    DeliveryAttempt sendPayload(String channel, Map<String, Object> payload, String notificationId) {
        NotificationProperties.ExternalChannel config = properties.channel(channel);
        if (!isConfigured(channel)) {
            return DeliveryAttempt.skipped("CHANNEL_PENDING_CONFIGURATION");
        }

        String normalizedChannel = channel.toUpperCase(Locale.ROOT);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.add("X-Crypto-Notification-Channel", normalizedChannel);
        if (!isBlank(notificationId)) {
            headers.add("Idempotency-Key", notificationId);
        }
        if (!AlertNotificationRoutingService.CHANNEL_TELEGRAM.equals(normalizedChannel)
                && !isBlank(config.getSecret())) {
            headers.setBearerAuth(config.getSecret());
        }

        try {
            ResponseEntity<String> response = channelClients.get(normalizedChannel).postForEntity(
                    endpoint(normalizedChannel, config), new HttpEntity<>(payload, headers), String.class);
            if (response.getStatusCode().is2xxSuccessful()) {
                return DeliveryAttempt.delivered("EXTERNAL_DELIVERED");
            }
            return DeliveryAttempt.failed("EXTERNAL_DELIVERY_FAILED_" + response.getStatusCode().value());
        } catch (HttpStatusCodeException ex) {
            return DeliveryAttempt.failed("EXTERNAL_DELIVERY_FAILED_" + ex.getStatusCode().value());
        } catch (Exception ex) {
            log.warn("通知外送失败: channel={}, notificationId={}, failureType={}",
                    normalizedChannel,
                    notificationId,
                    ex.getClass().getSimpleName());
            return DeliveryAttempt.failed("EXTERNAL_DELIVERY_FAILED");
        }
    }

    public boolean isConfigured(String channel) {
        NotificationProperties.ExternalChannel config = properties.channel(channel);
        if (config == null || !config.isEnabled()) {
            return false;
        }
        if (config instanceof NotificationProperties.TelegramChannel telegram) {
            return !isBlank(telegram.getApiBaseUrl())
                    && !isBlank(telegram.getBotToken())
                    && !isBlank(telegram.getChatId());
        }
        return !isBlank(config.getUrl());
    }

    public String configuredStatus(String channel) {
        return isConfigured(channel) ? "READY" : "PENDING_CONFIGURATION";
    }

    Map<String, Object> preparePayload(String channel, AlertRecord alertRecord, String username) {
        if (AlertNotificationRoutingService.CHANNEL_TELEGRAM.equals(channel)) {
            Map<String, Object> telegramPayload = new LinkedHashMap<>();
            telegramPayload.put("chat_id", properties.getTelegram().getChatId());
            telegramPayload.put("text", telegramText(alertRecord, username));
            telegramPayload.put("disable_web_page_preview", true);
            return telegramPayload;
        }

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
        if (alertRecord != null && alertRecord.getAlertType() == AlertType.CEP_RULE_MATCH
                && alertRecord.getMetadata() != null) {
            Map<String, Object> ruleEvidence = new LinkedHashMap<>();
            for (String key : java.util.List.of("schemaVersion", "ruleId", "ruleVersion", "definitionHash",
                    "ruleName", "interval", "sequenceWindowMinutes", "matchedConditions", "matchSummary")) {
                if (alertRecord.getMetadata().containsKey(key)) {
                    ruleEvidence.put(key, alertRecord.getMetadata().get(key));
                }
            }
            payload.put("ruleEvidence", ruleEvidence);
        }
        payload.put("triggerTime", alertRecord == null ? null : alertRecord.getTriggerTime());
        payload.put("sentAt", DateTimeUtil.nowUtc());
        return payload;
    }

    private String endpoint(String channel, NotificationProperties.ExternalChannel config) {
        if (!AlertNotificationRoutingService.CHANNEL_TELEGRAM.equals(channel)) {
            return config.getUrl();
        }
        NotificationProperties.TelegramChannel telegram = properties.getTelegram();
        String baseUrl = telegram.getApiBaseUrl().endsWith("/")
                ? telegram.getApiBaseUrl().substring(0, telegram.getApiBaseUrl().length() - 1)
                : telegram.getApiBaseUrl();
        return baseUrl + "/bot" + telegram.getBotToken() + "/sendMessage";
    }

    private RestTemplate buildClient(
            RestTemplateBuilder restTemplateBuilder,
            NotificationProperties.ExternalChannel config) {
        Duration timeout = Duration.ofMillis(safeTimeout(config.getTimeoutMs()));
        return restTemplateBuilder
                .connectTimeout(timeout)
                .readTimeout(timeout)
                .build();
    }

    private String telegramText(AlertRecord alertRecord, String username) {
        String symbol = alertRecord == null ? "" : safeString(alertRecord.getSymbol());
        String severity = alertRecord == null || alertRecord.getSeverity() == null
                ? "" : alertRecord.getSeverity().name();
        String message = alertRecord == null ? "" : safeString(alertRecord.getMessage());
        if (alertRecord != null && alertRecord.getAlertType() == AlertType.CEP_RULE_MATCH
                && alertRecord.getMetadata() != null
                && alertRecord.getMetadata().get("matchSummary") instanceof String summary) {
            message += "\n" + summary;
        }
        return "[Crypto Alert] " + severity + " " + symbol
                + (username == null || username.isBlank() ? "" : " @" + username)
                + "\n" + message;
    }

    private static long safeTimeout(long value) {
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
