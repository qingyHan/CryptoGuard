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
    void enqueueRejectsAlertWithoutTenantBeforePersistingOrResolvingRecipients() {
        AlertRecord alert = alert("alert-no-tenant", "BTC-USDT");
        alert.setTenantId(null);

        assertThrows(IllegalArgumentException.class, () -> service().enqueueAlert(alert));
        verifyNoInteractions(deliveryMapper, ruleMapper, symbolPreferenceMapper, userMapper);
    }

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

        service.enqueueAlert(alert("alert-001", "BTC-USDT"));
        verifyNoInteractions(webSocketPushService);

        ArgumentCaptor<AlertNotificationDelivery> deliveryCaptor =
                ArgumentCaptor.forClass(AlertNotificationDelivery.class);
        verify(deliveryMapper, times(2)).insert(deliveryCaptor.capture());
        AlertNotificationDelivery delivery = deliveryCaptor.getValue();
        assertEquals(42L, delivery.getUserId());
        assertEquals("alice", delivery.getUsername());
        assertEquals("PENDING", delivery.getDeliveryStatus());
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
        when(externalChannelClient.preparePayload(any(String.class), any(AlertRecord.class), eq("alice")))
                .thenAnswer(invocation -> Map.of(
                        "channel", invocation.getArgument(0, String.class),
                        "message", "critical alert"));

        AlertRecord criticalAlert = alert("alert-critical", "BTC-USDT");
        criticalAlert.setSeverity(AlertSeverity.CRITICAL);

        service.enqueueAlert(criticalAlert);
        ArgumentCaptor<AlertNotificationDelivery> deliveryCaptor =
                ArgumentCaptor.forClass(AlertNotificationDelivery.class);
        verify(deliveryMapper, times(5)).insert(deliveryCaptor.capture());

        List<AlertNotificationDelivery> deliveries = deliveryCaptor.getAllValues().subList(1, 5);
        assertEquals(List.of("IN_APP_WEBSOCKET", "WEBHOOK", "EMAIL", "TELEGRAM"),
                deliveries.stream().map(AlertNotificationDelivery::getChannel).toList());
        assertTrue(deliveries.subList(1, 4).stream()
                .allMatch(delivery -> delivery.getPayloadJson().contains("critical alert")));
        assertEquals(List.of("PENDING", "PENDING", "PENDING", "PENDING"),
                deliveries.stream().map(AlertNotificationDelivery::getDeliveryStatus).toList());
        verify(externalChannelClient, never()).sendPayload(anyString(), any(), anyString());
    }

    @Test
    void routeAlertShouldPersistSkippedWhenNoSubscribers() {
        AlertNotificationRoutingService service = service();
        when(symbolPreferenceMapper.selectList(anyQueryWrapper())).thenReturn(List.of());

        service.enqueueAlert(alert("alert-002", "ETH-USDT"));
        verifyNoInteractions(userMapper, webSocketPushService);
        ArgumentCaptor<AlertNotificationDelivery> deliveryCaptor =
                ArgumentCaptor.forClass(AlertNotificationDelivery.class);
        verify(deliveryMapper, times(2)).insert(deliveryCaptor.capture());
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

        service.enqueueAlert(alert);
        verifyNoInteractions(webSocketPushService);
        ArgumentCaptor<AlertNotificationDelivery> deliveryCaptor =
                ArgumentCaptor.forClass(AlertNotificationDelivery.class);
        verify(deliveryMapper, times(2)).insert(deliveryCaptor.capture());
        assertEquals("SKIPPED", deliveryCaptor.getValue().getDeliveryStatus());
        assertEquals("NO_SUBSCRIBERS", deliveryCaptor.getValue().getRoutingReason());
        assertEquals(42L, deliveryCaptor.getValue().getUserId());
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

        service.enqueueAlert(alert("alert-disabled", "BTC-USDT"));
        verifyNoInteractions(webSocketPushService);
        ArgumentCaptor<AlertNotificationDelivery> deliveryCaptor =
                ArgumentCaptor.forClass(AlertNotificationDelivery.class);
        verify(deliveryMapper, times(2)).insert(deliveryCaptor.capture());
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
                        .build(),
                // C-09：次数用尽的死信单独计数，不混入失败（失败仍会重试）
                AlertNotificationDelivery.builder()
                        .tenantId(1L)
                        .userId(42L)
                        .symbol("SOL-USDT")
                        .deliveryStatus("DEAD_LETTER")
                        .channel("WEBHOOK")
                        .build()));
        when(symbolPreferenceMapper.selectList(anyQueryWrapper())).thenReturn(List.of(
                UserSymbolPreference.builder().symbol("BTC-USDT").build()));

        Map<String, Object> overview = service.getNotificationOverview(1L, 42L, 20);

        assertEquals(List.of("BTC-USDT"), overview.get("subscriptions"));
        assertInstanceOf(List.class, overview.get("channels"));
        Map<?, ?> summary = (Map<?, ?>) overview.get("summary");
        assertEquals(1L, summary.get("recentDelivered"));
        assertEquals(1L, summary.get("recentFailed"));
        assertEquals(1L, summary.get("recentDeadLettered"));
        assertEquals(2L, summary.get("externalAuditSkipped"));
        assertEquals(5, ((List<?>) overview.get("deliveries")).size());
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
    void manualRetryUsesTheSameDurableDispatcher() {
        AlertNotificationRoutingService service = service();
        AlertNotificationDispatcher dispatcher = org.mockito.Mockito.mock(AlertNotificationDispatcher.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "dispatcher", dispatcher);

        assertThrows(AccessDeniedException.class, () -> service.retryFailedDeliveries(null, null, 10));
        verifyNoInteractions(dispatcher);

        when(dispatcher.retryFailedDeliveries(1L, 42L, 10)).thenReturn(Map.of("scanned", 1));
        assertEquals(1, service.retryFailedDeliveries(1L, 42L, 10).get("scanned"));
        verifyNoInteractions(externalChannelClient);
    }

    @Test
    void saveNotificationRuleShouldPersistTelegramRuleForCurrentUser() {
        AlertNotificationRoutingService service = new AlertNotificationRoutingService(
                deliveryMapper,
                ruleMapper,
                symbolPreferenceMapper,
                userMapper,
                org.mockito.Mockito.mock(AlertNotificationDispatcher.class),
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
                org.mockito.Mockito.mock(AlertNotificationDispatcher.class),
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
                org.mockito.Mockito.mock(AlertNotificationDispatcher.class),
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
                org.mockito.Mockito.mock(AlertNotificationDispatcher.class),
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
