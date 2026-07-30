package com.crypto.api.service;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.crypto.api.entity.AlertNotificationDelivery;
import com.crypto.api.entity.AlertNotificationRule;
import com.crypto.api.entity.User;
import com.crypto.api.entity.UserSymbolPreference;
import com.crypto.api.repository.AlertNotificationDeliveryMapper;
import com.crypto.api.repository.AlertNotificationRuleMapper;
import com.crypto.api.repository.UserMapper;
import com.crypto.api.repository.UserSymbolPreferenceMapper;
import com.crypto.api.websocket.WebSocketPushService;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static com.crypto.api.testsupport.MockitoGenericSupport.anyQueryWrapper;
import static com.crypto.api.testsupport.MockitoGenericSupport.anyUpdateWrapper;
import static com.crypto.api.testsupport.MockitoGenericSupport.mapCaptor;
import static com.crypto.api.testsupport.MockitoGenericSupport.updateWrapperCaptor;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AlertNotificationRoutingServiceTest {

    @Mock
    private AlertNotificationDeliveryMapper deliveryMapper;

    @Mock
    private AlertNotificationRuleMapper ruleMapper;

    @Mock
    private UserSymbolPreferenceMapper symbolPreferenceMapper;

    @Mock
    private UserMapper userMapper;

    @Mock
    private WebSocketPushService webSocketPushService;

    @Mock
    private AlertNotificationChannelClient externalChannelClient;

    @Test
    void routeAlertShouldPushToSubscribedUserAndPersistDelivery() {
        AlertNotificationRoutingService service = service();
        when(symbolPreferenceMapper.selectList(anyQueryWrapper())).thenReturn(List.of(
                UserSymbolPreference.builder()
                        .tenantId(1L)
                        .userId(42L)
                        .symbol("BTC-USDT")
                        .build()));
        when(userMapper.selectBatchIds(any())).thenReturn(List.of(User.builder()
                .id(42L)
                .tenantId(1L)
                .username("alice")
                .status(1)
                .build()));
        when(webSocketPushService.pushToUser(eq("alice"), any())).thenReturn(true);

        AlertNotificationRoutingService.AlertNotificationRoutingResult result =
                service.routeAlert(alert("alert-001", "BTC-USDT"));

        assertEquals(1, result.deliveredCount());
        assertEquals(0, result.failedCount());
        ArgumentCaptor<Map<String, Object>> payloadCaptor = mapCaptor();
        verify(webSocketPushService).pushToUser(eq("alice"), payloadCaptor.capture());
        assertEquals("ALERT", payloadCaptor.getValue().get("type"));
        assertEquals("BTC-USDT", payloadCaptor.getValue().get("symbol"));

        ArgumentCaptor<AlertNotificationDelivery> deliveryCaptor =
                ArgumentCaptor.forClass(AlertNotificationDelivery.class);
        verify(deliveryMapper).insert(deliveryCaptor.capture());
        AlertNotificationDelivery delivery = deliveryCaptor.getValue();
        assertEquals(42L, delivery.getUserId());
        assertEquals("alice", delivery.getUsername());
        assertEquals("DELIVERED", delivery.getDeliveryStatus());
        assertEquals("IN_APP_WEBSOCKET", delivery.getChannel());
    }

    @Test
    void routeCriticalAlertShouldAuditExternalChannelsWithoutPretendingDelivery() {
        AlertNotificationRoutingService service = service();
        when(symbolPreferenceMapper.selectList(anyQueryWrapper())).thenReturn(List.of(
                UserSymbolPreference.builder()
                        .tenantId(1L)
                        .userId(42L)
                        .symbol("BTC-USDT")
                        .build()));
        when(userMapper.selectBatchIds(any())).thenReturn(List.of(User.builder()
                .id(42L)
                .tenantId(1L)
                .username("alice")
                .status(1)
                .build()));
        when(webSocketPushService.pushToUser(eq("alice"), any())).thenReturn(true);
        when(externalChannelClient.preparePayload(any(String.class), any(AlertRecord.class), eq("alice")))
                .thenAnswer(invocation -> Map.of(
                        "channel", invocation.getArgument(0, String.class),
                        "message", "critical alert"));
        when(externalChannelClient.sendPayload(any(String.class), any(), eq("alert-critical")))
                .thenReturn(AlertNotificationChannelClient.DeliveryAttempt.skipped(
                        "CHANNEL_PENDING_CONFIGURATION"));
        AlertRecord criticalAlert = alert("alert-critical", "BTC-USDT");
        criticalAlert.setSeverity(AlertSeverity.CRITICAL);

        AlertNotificationRoutingService.AlertNotificationRoutingResult result =
                service.routeAlert(criticalAlert);

        assertEquals(1, result.deliveredCount());
        assertEquals(0, result.failedCount());
        assertEquals(3, result.skippedCount());
        ArgumentCaptor<AlertNotificationDelivery> deliveryCaptor =
                ArgumentCaptor.forClass(AlertNotificationDelivery.class);
        verify(deliveryMapper, times(4)).insert(deliveryCaptor.capture());

        List<AlertNotificationDelivery> deliveries = deliveryCaptor.getAllValues();
        assertEquals(List.of("IN_APP_WEBSOCKET", "WEBHOOK", "EMAIL", "TELEGRAM"),
                deliveries.stream().map(AlertNotificationDelivery::getChannel).toList());
        assertTrue(deliveries.subList(1, 4).stream()
                .allMatch(delivery -> delivery.getPayloadJson().contains("critical alert")));
        assertEquals(List.of("DELIVERED", "SKIPPED", "SKIPPED", "SKIPPED"),
                deliveries.stream().map(AlertNotificationDelivery::getDeliveryStatus).toList());
        assertTrue(List.of("QUIET_HOURS", "CHANNEL_PENDING_CONFIGURATION")
                .contains(deliveries.get(1).getRoutingReason()));
    }

    @Test
    void routeAlertShouldPersistSkippedWhenNoSubscribers() {
        AlertNotificationRoutingService service = service();
        when(symbolPreferenceMapper.selectList(anyQueryWrapper())).thenReturn(List.of());

        AlertNotificationRoutingService.AlertNotificationRoutingResult result =
                service.routeAlert(alert("alert-002", "ETH-USDT"));

        assertEquals(0, result.deliveredCount());
        assertEquals(1, result.skippedCount());
        verifyNoInteractions(userMapper, webSocketPushService);
        ArgumentCaptor<AlertNotificationDelivery> deliveryCaptor =
                ArgumentCaptor.forClass(AlertNotificationDelivery.class);
        verify(deliveryMapper).insert(deliveryCaptor.capture());
        assertEquals("SKIPPED", deliveryCaptor.getValue().getDeliveryStatus());
        assertEquals("NO_SUBSCRIBERS", deliveryCaptor.getValue().getRoutingReason());
    }

    @Test
    void routeAlertShouldNotPushDirectAlertAcrossTenantBoundary() {
        AlertNotificationRoutingService service = service();
        AlertRecord alert = alert("alert-direct", "BTC-USDT");
        alert.setUserId(42L);
        when(userMapper.selectById(42L)).thenReturn(User.builder()
                .id(42L)
                .tenantId(2L)
                .username("alice")
                .status(1)
                .build());

        AlertNotificationRoutingService.AlertNotificationRoutingResult result = service.routeAlert(alert);

        assertEquals(0, result.deliveredCount());
        assertEquals(1, result.skippedCount());
        verifyNoInteractions(webSocketPushService);
        ArgumentCaptor<AlertNotificationDelivery> deliveryCaptor =
                ArgumentCaptor.forClass(AlertNotificationDelivery.class);
        verify(deliveryMapper).insert(deliveryCaptor.capture());
        assertEquals("SKIPPED", deliveryCaptor.getValue().getDeliveryStatus());
        assertEquals("NO_SUBSCRIBERS", deliveryCaptor.getValue().getRoutingReason());
    }

    @Test
    void routeAlertShouldSkipDisabledSubscribedUser() {
        AlertNotificationRoutingService service = service();
        when(symbolPreferenceMapper.selectList(anyQueryWrapper())).thenReturn(List.of(
                UserSymbolPreference.builder()
                        .tenantId(1L)
                        .userId(42L)
                        .symbol("BTC-USDT")
                        .build()));
        when(userMapper.selectBatchIds(any())).thenReturn(List.of(User.builder()
                .id(42L)
                .tenantId(1L)
                .username("alice")
                .status(0)
                .build()));

        AlertNotificationRoutingService.AlertNotificationRoutingResult result =
                service.routeAlert(alert("alert-disabled", "BTC-USDT"));

        assertEquals(0, result.deliveredCount());
        assertEquals(1, result.skippedCount());
        verifyNoInteractions(webSocketPushService);
        ArgumentCaptor<AlertNotificationDelivery> deliveryCaptor =
                ArgumentCaptor.forClass(AlertNotificationDelivery.class);
        verify(deliveryMapper).insert(deliveryCaptor.capture());
        assertEquals("SKIPPED", deliveryCaptor.getValue().getDeliveryStatus());
        assertEquals("NO_SUBSCRIBERS", deliveryCaptor.getValue().getRoutingReason());
    }

    @Test
    void getNotificationOverviewShouldExposeSubscriptionsChannelsAndSummary() {
        AlertNotificationRoutingService service = service();
        when(deliveryMapper.selectList(anyQueryWrapper())).thenReturn(List.of(
                AlertNotificationDelivery.builder()
                        .tenantId(1L)
                        .userId(42L)
                        .symbol("BTC-USDT")
                        .deliveryStatus("DELIVERED")
                        .channel("IN_APP_WEBSOCKET")
                        .build(),
                AlertNotificationDelivery.builder()
                        .tenantId(1L)
                        .userId(42L)
                        .symbol("ETH-USDT")
                        .deliveryStatus("FAILED")
                        .channel("IN_APP_WEBSOCKET")
                        .build(),
                AlertNotificationDelivery.builder()
                        .tenantId(1L)
                        .userId(42L)
                        .symbol("BTC-USDT")
                        .deliveryStatus("SKIPPED")
                        .channel("WEBHOOK")
                        .build(),
                AlertNotificationDelivery.builder()
                        .tenantId(1L)
                        .userId(42L)
                        .symbol("BTC-USDT")
                        .deliveryStatus("SKIPPED")
                        .channel("EMAIL")
                        .build()));
        when(symbolPreferenceMapper.selectList(anyQueryWrapper())).thenReturn(List.of(
                UserSymbolPreference.builder().symbol("BTC-USDT").build()));

        Map<String, Object> overview = service.getNotificationOverview(1L, 42L, 20);

        assertEquals(List.of("BTC-USDT"), overview.get("subscriptions"));
        assertInstanceOf(List.class, overview.get("channels"));
        Map<?, ?> summary = (Map<?, ?>) overview.get("summary");
        assertEquals(1L, summary.get("recentDelivered"));
        assertEquals(1L, summary.get("recentFailed"));
        assertEquals(2L, summary.get("externalAuditSkipped"));
        assertEquals(4, ((List<?>) overview.get("deliveries")).size());
        assertInstanceOf(Map.class, overview.get("quietHours"));
        Map<?, ?> fatigue = (Map<?, ?>) overview.get("fatigue");
        assertEquals(3, fatigue.get("threshold"));
        assertEquals(List.of("BTC-USDT"), fatigue.get("fatiguedSymbols"));
    }

    @Test
    void markDeliveryReadShouldRestrictByTenantAndUser() {
        AlertNotificationRoutingService service = service();
        when(deliveryMapper.update(isNull(), anyUpdateWrapper())).thenReturn(1);

        assertTrue(service.markDeliveryRead(1L, 42L, 9L));

        verify(deliveryMapper).update(isNull(), anyUpdateWrapper());
    }

    @Test
    void retryFailedDeliveriesShouldResendExternalChannelAndUpdateAudit() {
        AlertNotificationRoutingService service = service();
        AlertNotificationDelivery failedWebhook = AlertNotificationDelivery.builder()
                .id(77L)
                .tenantId(1L)
                .userId(42L)
                .username("alice")
                .alertRecordId(100L)
                .alertId("alert-retry")
                .symbol("BTC-USDT")
                .severity("CRITICAL")
                .channel("WEBHOOK")
                .deliveryStatus("FAILED")
                .createdAt(LocalDateTime.of(2026, 4, 30, 12, 0))
                .build();
        when(deliveryMapper.selectList(anyQueryWrapper())).thenReturn(List.of(failedWebhook));
        when(externalChannelClient.send(eq("WEBHOOK"), any(AlertRecord.class), eq("alice")))
                .thenReturn(AlertNotificationChannelClient.DeliveryAttempt.delivered("EXTERNAL_DELIVERED"));

        Map<String, Object> result = service.retryFailedDeliveries(1L, 42L, 10);

        assertEquals(1, result.get("scanned"));
        assertEquals(1, result.get("delivered"));
        ArgumentCaptor<AlertNotificationDelivery> deliveryCaptor =
                ArgumentCaptor.forClass(AlertNotificationDelivery.class);
        verify(deliveryMapper).updateById(deliveryCaptor.capture());
        assertEquals("DELIVERED", deliveryCaptor.getValue().getDeliveryStatus());
        assertEquals("RETRY_EXTERNAL_DELIVERED", deliveryCaptor.getValue().getRoutingReason());
    }

    @Test
    @SuppressWarnings("unchecked")
    void retryFailedDeliveriesShouldReusePersistedProviderPayload() {
        AlertNotificationRoutingService service = service();
        AlertNotificationDelivery failedEmail = AlertNotificationDelivery.builder()
                .id(78L)
                .tenantId(1L)
                .userId(42L)
                .username("alice")
                .alertId("alert-retry-payload")
                .channel("EMAIL")
                .deliveryStatus("FAILED")
                .payloadJson("{\"message\":\"original message\",\"alertId\":\"alert-retry-payload\"}")
                .createdAt(LocalDateTime.of(2026, 4, 30, 12, 0))
                .build();
        when(deliveryMapper.selectList(anyQueryWrapper())).thenReturn(List.of(failedEmail));
        when(externalChannelClient.sendPayload(
                eq("EMAIL"), any(), eq("alert-retry-payload")))
                .thenReturn(AlertNotificationChannelClient.DeliveryAttempt.delivered("EXTERNAL_DELIVERED"));

        service.retryFailedDeliveries(1L, 42L, 10);

        ArgumentCaptor<Map<String, Object>> payloadCaptor = ArgumentCaptor.forClass(Map.class);
        verify(externalChannelClient).sendPayload(
                eq("EMAIL"), payloadCaptor.capture(), eq("alert-retry-payload"));
        assertEquals("original message", payloadCaptor.getValue().get("message"));
        verify(externalChannelClient, never()).send(anyString(), any(AlertRecord.class), anyString());
    }

    @Test
    void retryFailedDeliveriesShouldNotWrapExternalCallsInTransaction() throws Exception {
        Method method = AlertNotificationRoutingService.class.getMethod(
                "retryFailedDeliveries", Long.class, Long.class, int.class);

        assertFalse(method.isAnnotationPresent(Transactional.class));
    }

    @Test
    void saveNotificationRuleShouldPersistTelegramRuleForCurrentUser() {
        AlertNotificationRoutingService service = new AlertNotificationRoutingService(
                deliveryMapper,
                ruleMapper,
                symbolPreferenceMapper,
                userMapper,
                webSocketPushService,
                externalChannelClient,
                () -> LocalDateTime.of(2026, 4, 30, 12, 0));

        AlertNotificationRule rule = service.saveNotificationRule(1L, 42L, Map.of(
                "name", "critical-telegram",
                "symbolPattern", "BTC-*",
                "severityMin", "CRITICAL",
                "channel", "TELEGRAM",
                "enabled", true));

        assertEquals(1L, rule.getTenantId());
        assertEquals(42L, rule.getUserId());
        assertEquals("TELEGRAM", rule.getChannel());
        assertEquals("CRITICAL", rule.getSeverityMin());
        verify(ruleMapper).insert(any(AlertNotificationRule.class));
    }

    @Test
    void saveNotificationRuleShouldScopeUpdateToCurrentTenantAndUser() {
        AlertNotificationRoutingService service = new AlertNotificationRoutingService(
                deliveryMapper,
                ruleMapper,
                symbolPreferenceMapper,
                userMapper,
                webSocketPushService,
                externalChannelClient,
                () -> LocalDateTime.of(2026, 4, 30, 12, 0));
        when(ruleMapper.update(any(AlertNotificationRule.class), anyUpdateWrapper())).thenReturn(1);

        AlertNotificationRule rule = service.saveNotificationRule(1L, 42L, Map.of(
                "id", 7L,
                "name", "critical-telegram",
                "symbolPattern", "BTC-*",
                "severityMin", "CRITICAL",
                "channel", "TELEGRAM",
                "enabled", true));

        assertEquals(7L, rule.getId());
        assertEquals(1L, rule.getTenantId());
        assertEquals(42L, rule.getUserId());
        ArgumentCaptor<UpdateWrapper<AlertNotificationRule>> wrapperCaptor = updateWrapperCaptor();
        verify(ruleMapper).update(any(AlertNotificationRule.class), wrapperCaptor.capture());
        String sqlSegment = wrapperCaptor.getValue().getSqlSegment().toLowerCase();
        assertTrue(sqlSegment.contains("id"));
        assertTrue(sqlSegment.contains("tenant_id"));
        assertTrue(sqlSegment.contains("user_id"));
        verify(ruleMapper, never()).updateById(any(AlertNotificationRule.class));
    }

    @Test
    void saveNotificationRuleShouldRejectUpdateOutsideCurrentScope() {
        AlertNotificationRoutingService service = new AlertNotificationRoutingService(
                deliveryMapper,
                ruleMapper,
                symbolPreferenceMapper,
                userMapper,
                webSocketPushService,
                externalChannelClient,
                () -> LocalDateTime.of(2026, 4, 30, 12, 0));
        when(ruleMapper.update(any(AlertNotificationRule.class), anyUpdateWrapper())).thenReturn(0);

        assertThrows(AccessDeniedException.class, () -> service.saveNotificationRule(1L, 42L, Map.of(
                "id", 7L,
                "name", "critical-telegram",
                "channel", "TELEGRAM")));
        verify(ruleMapper, never()).updateById(any(AlertNotificationRule.class));
    }

    private AlertNotificationRoutingService service() {
        return new AlertNotificationRoutingService(
                deliveryMapper,
                symbolPreferenceMapper,
                userMapper,
                webSocketPushService,
                externalChannelClient,
                () -> LocalDateTime.of(2026, 4, 30, 12, 0));
    }

    private AlertRecord alert(String alertId, String symbol) {
        return AlertRecord.builder()
                .id(100L)
                .tenantId(1L)
                .alertId(alertId)
                .alertType(AlertType.PRICE_SPIKE)
                .symbol(symbol)
                .severity(AlertSeverity.HIGH)
                .currentPrice(new BigDecimal("100"))
                .changePercent(new BigDecimal("3.2"))
                .message("price spike")
                .routingChannel("priority")
                .triggerTime(LocalDateTime.of(2026, 4, 30, 12, 0))
                .build();
    }
}
