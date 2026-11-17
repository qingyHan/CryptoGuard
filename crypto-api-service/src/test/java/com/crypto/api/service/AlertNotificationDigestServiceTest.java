package com.crypto.api.service;

import com.crypto.api.config.NotificationProperties;
import com.crypto.api.entity.AlertNotificationDelivery;
import com.crypto.api.entity.AlertNotificationRule;
import com.crypto.api.entity.User;
import com.crypto.api.repository.AlertNotificationDeliveryMapper;
import com.crypto.api.repository.AlertNotificationRuleMapper;
import com.crypto.api.repository.UserMapper;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AlertNotificationDigestServiceTest {

    @Mock
    private AlertNotificationDeliveryMapper deliveryMapper;

    @Mock
    private AlertNotificationRuleMapper ruleMapper;

    @Mock
    private AlertNotificationChannelClient channelClient;
    @Mock
    private UserMapper users;

    @Mock
    private ScheduledJobCoordinator scheduledJobCoordinator;

    @Test
    @SuppressWarnings("unchecked")
    void digestShouldDeduplicateAlertsAndPersistRetryablePayloadBeforeDelivery() {
        NotificationProperties properties = enabledProperties();
        AlertNotificationDelivery first = delivery(1L, "alert-1", "BTC-USDT", "HIGH", 1);
        AlertNotificationDelivery duplicate = delivery(2L, "alert-1", "BTC-USDT", "HIGH", 2);
        AlertNotificationDelivery second = delivery(3L, "alert-2", "ETH-USDT", "MEDIUM", 3);
        when(channelClient.isConfigured(AlertNotificationRoutingService.CHANNEL_EMAIL)).thenReturn(true);
        when(deliveryMapper.selectList(any()))
                .thenReturn(List.of())
                .thenReturn(List.of(first, duplicate, second))
                .thenReturn(List.of());
        when(ruleMapper.selectList(any())).thenReturn(List.of(emailRule("*", "LOW")));
        activeRecipientInTenant(1L);
        when(channelClient.sendPayload(
                eq(AlertNotificationRoutingService.CHANNEL_EMAIL), any(), anyString()))
                .thenReturn(AlertNotificationChannelClient.DeliveryAttempt.delivered("EXTERNAL_DELIVERED"));

        AlertNotificationDigestService service = service(properties);
        AlertNotificationDigestService.DigestRunResult result =
                service.deliverPreviousDayDigest();

        assertEquals(1, result.groups());
        assertEquals(1, result.delivered());
        assertEquals(0, result.failed());
        ArgumentCaptor<AlertNotificationDelivery> digestCaptor =
                ArgumentCaptor.forClass(AlertNotificationDelivery.class);
        verify(deliveryMapper).insert(digestCaptor.capture());
        AlertNotificationDelivery digest = digestCaptor.getValue();
        assertEquals("ALERT_DIGEST", digest.getNotificationType());
        assertEquals("alert-digest:2026-07-29", digest.getIdempotencyKey());
        assertEquals(LocalDateTime.of(2026, 7, 29, 0, 0), digest.getWindowStart());
        assertEquals(LocalDateTime.of(2026, 7, 30, 0, 0), digest.getWindowEnd());
        assertEquals(AlertNotificationRoutingService.STATUS_DELIVERED, digest.getDeliveryStatus());
        assertTrue(digest.getPayloadJson().contains("\"alertCount\":2"));

        ArgumentCaptor<Map<String, Object>> payloadCaptor = ArgumentCaptor.forClass(Map.class);
        verify(channelClient).sendPayload(
                eq(AlertNotificationRoutingService.CHANNEL_EMAIL),
                payloadCaptor.capture(),
                eq("alert-digest:2026-07-29:t1:u42"));
        Map<String, Object> payload = payloadCaptor.getValue();
        assertEquals(2, payload.get("alertCount"));
        Map<?, ?> severityCounts = (Map<?, ?>) payload.get("severityCounts");
        assertEquals(1L, ((Number) severityCounts.get("HIGH")).longValue());
        assertEquals(1L, ((Number) severityCounts.get("MEDIUM")).longValue());
        assertFalse((Boolean) payload.get("sampleTruncated"));
        verify(deliveryMapper).updateById(digest);
    }

    @Test
    void digestShouldRequireExplicitEmailRule() {
        NotificationProperties properties = enabledProperties();
        when(channelClient.isConfigured(AlertNotificationRoutingService.CHANNEL_EMAIL)).thenReturn(true);
        when(deliveryMapper.selectList(any()))
                .thenReturn(List.of())
                .thenReturn(List.of(delivery(1L, "alert-1", "BTC-USDT", "HIGH", 1)));
        when(ruleMapper.selectList(any())).thenReturn(List.of());

        AlertNotificationDigestService.DigestRunResult result =
                service(properties).deliverPreviousDayDigest();

        assertEquals(0, result.groups());
        verify(deliveryMapper, never()).insert(any());
        verify(channelClient, never()).sendPayload(anyString(), any(), anyString());
    }

    @Test
    void digestShouldRetryPersistedPayloadBeforeBuildingNewWindow() {
        NotificationProperties properties = enabledProperties();
        AlertNotificationDelivery failedDigest = AlertNotificationDelivery.builder()
                .id(99L)
                .tenantId(1L)
                .userId(42L)
                .username("alice")
                .channel(AlertNotificationRoutingService.CHANNEL_EMAIL)
                .deliveryStatus(AlertNotificationRoutingService.STATUS_FAILED)
                .notificationType("ALERT_DIGEST")
                .idempotencyKey("alert-digest:2026-07-28")
                .payloadJson("{\"type\":\"ALERT_DIGEST\",\"alertCount\":3}")
                .build();
        when(channelClient.isConfigured(AlertNotificationRoutingService.CHANNEL_EMAIL)).thenReturn(true);
        when(deliveryMapper.selectList(any()))
                .thenReturn(List.of(failedDigest))
                .thenReturn(List.of());
        when(ruleMapper.selectList(any())).thenReturn(List.of());
        activeRecipientInTenant(1L);
        when(channelClient.sendPayload(
                eq(AlertNotificationRoutingService.CHANNEL_EMAIL), any(), eq("alert-digest:2026-07-28:t1:u42")))
                .thenReturn(AlertNotificationChannelClient.DeliveryAttempt.delivered("EXTERNAL_DELIVERED"));

        service(properties).deliverPreviousDayDigest();

        assertEquals(AlertNotificationRoutingService.STATUS_DELIVERED, failedDigest.getDeliveryStatus());
        assertEquals(1, failedDigest.getAttemptCount());
        verify(deliveryMapper).updateById(failedDigest);
    }

    @Test
    void twoRecipientsOnSameDayUseDistinctOutboundIdempotencyKeysAndExhaustedRetriesEnterDeadLetter() {
        NotificationProperties properties = enabledProperties();
        properties.setMaxAttempts(2);
        properties.getDigest().setRetryLimit(1);

        AlertNotificationDelivery exhaustedDigest = AlertNotificationDelivery.builder()
                .id(88L)
                .tenantId(1L)
                .userId(42L)
                .username("alice")
                .channel(AlertNotificationRoutingService.CHANNEL_EMAIL)
                .deliveryStatus(AlertNotificationRoutingService.STATUS_FAILED)
                .attemptCount(1)
                .notificationType("ALERT_DIGEST")
                .idempotencyKey("alert-digest:2026-07-28")
                .payloadJson("{\"type\":\"ALERT_DIGEST\",\"alertCount\":1}")
                .build();

        AlertNotificationDelivery aliceAlert = delivery(1L, "alert-1", "BTC-USDT", "HIGH", 1);
        AlertNotificationDelivery bobAlert = AlertNotificationDelivery.builder()
                .id(2L)
                .tenantId(1L)
                .userId(43L)
                .username("bob")
                .alertId("alert-2")
                .symbol("ETH-USDT")
                .severity("HIGH")
                .channel(AlertNotificationRoutingService.CHANNEL_IN_APP_WEBSOCKET)
                .deliveryStatus(AlertNotificationRoutingService.STATUS_DELIVERED)
                .notificationType("ALERT")
                .createdAt(LocalDateTime.of(2026, 7, 29, 10, 2))
                .build();

        when(channelClient.isConfigured(AlertNotificationRoutingService.CHANNEL_EMAIL)).thenReturn(true);
        when(deliveryMapper.selectList(any()))
                .thenReturn(List.of(exhaustedDigest))
                .thenReturn(List.of(aliceAlert, bobAlert))
                .thenReturn(List.of())
                .thenReturn(List.of());
        AlertNotificationRule bobRule = AlertNotificationRule.builder()
                .id(2L).tenantId(1L).userId(43L).symbolPattern("*").severityMin("LOW")
                .channel(AlertNotificationRoutingService.CHANNEL_EMAIL).enabled(true).build();
        when(ruleMapper.selectList(any())).thenReturn(List.of(emailRule("*", "LOW"), bobRule));
        when(users.selectById(42L)).thenReturn(User.builder()
                .id(42L).tenantId(1L).username("alice").status(1).build());
        when(users.selectById(43L)).thenReturn(User.builder()
                .id(43L).tenantId(1L).username("bob").status(1).build());
        when(channelClient.sendPayload(
                eq(AlertNotificationRoutingService.CHANNEL_EMAIL), any(), eq("alert-digest:2026-07-28:t1:u42")))
                .thenReturn(AlertNotificationChannelClient.DeliveryAttempt.failed("TIMEOUT"));
        when(channelClient.sendPayload(
                eq(AlertNotificationRoutingService.CHANNEL_EMAIL), any(), eq("alert-digest:2026-07-29:t1:u42")))
                .thenReturn(AlertNotificationChannelClient.DeliveryAttempt.delivered("EXTERNAL_DELIVERED"));
        when(channelClient.sendPayload(
                eq(AlertNotificationRoutingService.CHANNEL_EMAIL), any(), eq("alert-digest:2026-07-29:t1:u43")))
                .thenReturn(AlertNotificationChannelClient.DeliveryAttempt.delivered("EXTERNAL_DELIVERED"));

        AlertNotificationDigestService.DigestRunResult result = service(properties).deliverPreviousDayDigest();

        assertEquals(AlertNotificationDispatcher.STATUS_DEAD_LETTER, exhaustedDigest.getDeliveryStatus());
        assertEquals("DIGEST_MAX_ATTEMPTS_EXHAUSTED:TIMEOUT", exhaustedDigest.getRoutingReason());
        assertEquals(2, exhaustedDigest.getAttemptCount());
        assertEquals(2, result.groups());
        assertEquals(2, result.delivered());
        verify(channelClient).sendPayload(
                eq(AlertNotificationRoutingService.CHANNEL_EMAIL), any(), eq("alert-digest:2026-07-29:t1:u42"));
        verify(channelClient).sendPayload(
                eq(AlertNotificationRoutingService.CHANNEL_EMAIL), any(), eq("alert-digest:2026-07-29:t1:u43"));
    }

    @Test
    void digestShouldSkipPersistedAndNewMailAfterTenantChange() {
        AlertNotificationDelivery oldDigest = delivery(99L, "old-digest", "MULTI", "HIGH", 1);
        oldDigest.setNotificationType(AlertNotificationDelivery.TYPE_ALERT_DIGEST);
        oldDigest.setDeliveryStatus(AlertNotificationRoutingService.STATUS_FAILED);
        when(channelClient.isConfigured(AlertNotificationRoutingService.CHANNEL_EMAIL)).thenReturn(true);
        when(deliveryMapper.selectList(any()))
                .thenReturn(List.of(oldDigest))
                .thenReturn(List.of(delivery(1L, "alert-1", "BTC-USDT", "HIGH", 2)))
                .thenReturn(List.of());
        when(ruleMapper.selectList(any())).thenReturn(List.of(emailRule("*", "LOW")));
        activeRecipientInTenant(2L);

        AlertNotificationDigestService.DigestRunResult result = service(enabledProperties()).deliverPreviousDayDigest();

        assertEquals(1, result.skipped());
        assertEquals(AlertNotificationRoutingService.STATUS_SKIPPED, oldDigest.getDeliveryStatus());
        assertEquals("DIGEST_RECIPIENT_SCOPE_CHANGED", oldDigest.getRoutingReason());
        verify(channelClient, never()).sendPayload(anyString(), any(), anyString());
    }

    @Test
    void scheduledEntryShouldRemainDisabledByDefault() {
        NotificationProperties properties = new NotificationProperties();

        AlertNotificationDigestService digestService = org.mockito.Mockito.mock(AlertNotificationDigestService.class);
        AlertNotificationDigestScheduler scheduler = new AlertNotificationDigestScheduler(
                properties, digestService, scheduledJobCoordinator);

        scheduler.deliverPreviousDayDigest();

        verify(scheduledJobCoordinator, never()).run(anyString(), any());
    }

    private AlertNotificationDigestService service(NotificationProperties properties) {
        return new AlertNotificationDigestService(
                properties,
                deliveryMapper,
                ruleMapper,
                channelClient,
                new AlertNotificationRecipientAccess(users),
                () -> LocalDateTime.of(2026, 7, 30, 0, 5));
    }

    private void activeRecipientInTenant(long tenantId) {
        when(users.selectById(42L)).thenReturn(User.builder()
                .id(42L).tenantId(tenantId).username("alice").status(1).build());
    }

    private NotificationProperties enabledProperties() {
        NotificationProperties properties = new NotificationProperties();
        properties.getDigest().setEnabled(true);
        return properties;
    }

    private AlertNotificationDelivery delivery(
            Long id,
            String alertId,
            String symbol,
            String severity,
            int minute) {
        return AlertNotificationDelivery.builder()
                .id(id)
                .tenantId(1L)
                .userId(42L)
                .username("alice")
                .alertId(alertId)
                .symbol(symbol)
                .severity(severity)
                .channel(AlertNotificationRoutingService.CHANNEL_IN_APP_WEBSOCKET)
                .deliveryStatus(AlertNotificationRoutingService.STATUS_DELIVERED)
                .notificationType("ALERT")
                .createdAt(LocalDateTime.of(2026, 7, 29, 10, minute))
                .build();
    }

    private AlertNotificationRule emailRule(String symbolPattern, String severityMin) {
        return AlertNotificationRule.builder()
                .id(1L)
                .tenantId(1L)
                .userId(42L)
                .symbolPattern(symbolPattern)
                .severityMin(severityMin)
                .channel(AlertNotificationRoutingService.CHANNEL_EMAIL)
                .enabled(true)
                .build();
    }
}
