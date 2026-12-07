package com.crypto.api.service;

import com.crypto.api.config.NotificationProperties;
import com.crypto.api.entity.AlertNotificationDelivery;
import com.crypto.api.entity.AlertNotificationRule;
import com.crypto.api.repository.AlertNotificationDeliveryMapper;
import com.crypto.api.repository.AlertNotificationRuleMapper;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.utils.JsonUtil;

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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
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
    private AlertNotificationDispatcher dispatcher;

    @Mock
    private ScheduledJobCoordinator scheduledJobCoordinator;

    @Test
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
        when(deliveryMapper.insert(any(AlertNotificationDelivery.class))).thenAnswer(call -> {
            ((AlertNotificationDelivery) call.getArgument(0)).setId(99L);
            return 1;
        });
        when(dispatcher.dispatchDigest(99L)).thenReturn(AlertNotificationRoutingService.STATUS_DELIVERED);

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
        assertEquals(AlertNotificationRoutingService.STATUS_PENDING, digest.getDeliveryStatus());
        assertTrue(digest.getPayloadJson().contains("\"alertCount\":2"));
        Map<String, Object> payload = JsonUtil.fromJsonToMap(digest.getPayloadJson());
        assertEquals(2, payload.get("alertCount"));
        Map<?, ?> severityCounts = (Map<?, ?>) payload.get("severityCounts");
        assertEquals(1L, ((Number) severityCounts.get("HIGH")).longValue());
        assertEquals(1L, ((Number) severityCounts.get("MEDIUM")).longValue());
        assertFalse((Boolean) payload.get("sampleTruncated"));

        verify(dispatcher).dispatchDigest(99L);
        verify(deliveryMapper, never()).updateById(any(AlertNotificationDelivery.class));
        verify(channelClient, never()).sendPayload(anyString(), any(), anyString());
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
        verify(deliveryMapper, never()).insert((AlertNotificationDelivery) any());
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
        when(dispatcher.dispatchDigest(99L)).thenReturn(AlertNotificationRoutingService.STATUS_DELIVERED);

        service(properties).deliverPreviousDayDigest();

        verify(dispatcher).dispatchDigest(99L);
        assertEquals(AlertNotificationRoutingService.STATUS_FAILED, failedDigest.getDeliveryStatus());
        verify(deliveryMapper, never()).updateById(any(AlertNotificationDelivery.class));
        verify(channelClient, never()).sendPayload(anyString(), any(), anyString());
    }

    @Test
    void existingDigestIsDispatchedWithoutReplacingItsPayload() {
        AlertNotificationDelivery existing = delivery(99L, "old-digest", "MULTI", "HIGH", 1);
        existing.setNotificationType(AlertNotificationDelivery.TYPE_ALERT_DIGEST);
        existing.setPayloadJson("{\"alertCount\":7}");
        when(channelClient.isConfigured(AlertNotificationRoutingService.CHANNEL_EMAIL)).thenReturn(true);
        when(deliveryMapper.selectList(any()))
                .thenReturn(List.of())
                .thenReturn(List.of(delivery(1L, "alert-1", "BTC-USDT", "HIGH", 2)))
                .thenReturn(List.of(existing));
        when(ruleMapper.selectList(any())).thenReturn(List.of(emailRule("*", "LOW")));
        when(dispatcher.dispatchDigest(99L)).thenReturn(AlertNotificationRoutingService.STATUS_SKIPPED);

        AlertNotificationDigestService.DigestRunResult result = service(enabledProperties()).deliverPreviousDayDigest();

        assertEquals(1, result.skipped());
        assertEquals("{\"alertCount\":7}", existing.getPayloadJson());
        verify(deliveryMapper, never()).insert(any(AlertNotificationDelivery.class));
        verify(dispatcher).dispatchDigest(99L);
        verify(channelClient, never()).sendPayload(anyString(), any(), anyString());
    }

    @Test
    void failedDigestInsertCannotStartDelivery() {
        when(channelClient.isConfigured(AlertNotificationRoutingService.CHANNEL_EMAIL)).thenReturn(true);
        when(deliveryMapper.selectList(any()))
                .thenReturn(List.of())
                .thenReturn(List.of(delivery(1L, "alert-1", "BTC-USDT", "HIGH", 1)))
                .thenReturn(List.of());
        when(ruleMapper.selectList(any())).thenReturn(List.of(emailRule("*", "LOW")));
        when(deliveryMapper.insert(any(AlertNotificationDelivery.class))).thenReturn(0);

        assertThrows(IllegalStateException.class, () -> service(enabledProperties()).deliverPreviousDayDigest());

        verifyNoInteractions(dispatcher);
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
                dispatcher,
                () -> LocalDateTime.of(2026, 7, 30, 0, 5));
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
