package com.crypto.api.service;

import com.crypto.api.entity.AlertNotificationDelivery;
import com.crypto.api.entity.User;
import com.crypto.api.port.outbound.RealtimeEventPublisher;
import com.crypto.api.repository.AlertNotificationDeliveryMapper;
import com.crypto.api.repository.UserMapper;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.JsonUtil;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AlertNotificationDispatcherTest {
    private final AlertNotificationDeliveryMapper mapper = mock(AlertNotificationDeliveryMapper.class);
    private final RealtimeEventPublisher realtime = mock(RealtimeEventPublisher.class);
    private final AlertNotificationChannelClient client = mock(AlertNotificationChannelClient.class);
    private final UserMapper users = mock(UserMapper.class);
    private final LocalDateTime noon = LocalDateTime.of(2026, 9, 12, 12, 0);

    @BeforeEach
    void activeRecipient() {
        when(users.selectById(42L)).thenReturn(User.builder()
                .id(42L).tenantId(1L).username("alice").status(1).build());
    }

    private AlertNotificationDispatcher dispatcher(LocalDateTime now) {
        return new AlertNotificationDispatcher(mapper, realtime, client, new AlertNotificationRecipientAccess(users),
                mock(PlatformTransactionManager.class), () -> now, 8);
    }

    private AlertNotificationDelivery task(String channel) {
        return AlertNotificationDelivery.builder().id(1L).notificationType("ALERT")
                .tenantId(1L).userId(42L)
                .channel(channel).username("alice").payloadJson("{\"message\":\"原始通知\"}")
                .idempotencyKey("alert:10:2:42:" + channel).attemptCount(0).deliveryStatus("PENDING").build();
    }

    @Test
    void retryKeepsOriginalPayloadAndStableIdentity() {
        AlertNotificationDelivery task = task("WEBHOOK");
        when(mapper.updateById(task)).thenReturn(1);
        when(client.sendPayload(eq("WEBHOOK"), anyMap(), eq(task.getIdempotencyKey())))
                .thenReturn(AlertNotificationChannelClient.DeliveryAttempt.failed("TIMEOUT"))
                .thenReturn(AlertNotificationChannelClient.DeliveryAttempt.delivered("ACCEPTED"));
        assertEquals("FAILED", dispatcher(noon).deliver(task));
        assertEquals(noon.plusSeconds(30), task.getNextAttemptAt());
        assertEquals("DELIVERED", dispatcher(noon.plusMinutes(1)).deliver(task));
        verify(client, times(2)).sendPayload("WEBHOOK", Map.of("message", "原始通知"), task.getIdempotencyKey());
        assertEquals(2, task.getAttemptCount());
    }

    @Test
    void aDeliveryThatKeepsFailingGivesUpAfterTheMaximumAttempts() {
        // C-09：此前失败投递没有上限，退避封顶 1 小时后永久重试
        AlertNotificationDelivery task = task("WEBHOOK");
        task.setAttemptCount(6);
        when(mapper.updateById(task)).thenReturn(1);
        when(client.sendPayload(eq("WEBHOOK"), anyMap(), eq(task.getIdempotencyKey())))
                .thenReturn(AlertNotificationChannelClient.DeliveryAttempt.failed("TIMEOUT"));
        io.micrometer.core.instrument.simple.SimpleMeterRegistry registry =
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        AlertNotificationDispatcher meteredDispatcher = new AlertNotificationDispatcher(
                mapper, realtime, client, new AlertNotificationRecipientAccess(users),
                mock(PlatformTransactionManager.class), () -> noon, 8, registry);

        assertEquals("FAILED", meteredDispatcher.deliver(task));
        assertEquals(7, task.getAttemptCount());
        assertNotNull(task.getNextAttemptAt());
        assertEquals(0.0d, registry.counter("notification.delivery.dead_letter", "channel", "WEBHOOK").count());

        AlertNotificationDispatcher laterDispatcher = new AlertNotificationDispatcher(
                mapper, realtime, client, new AlertNotificationRecipientAccess(users),
                mock(PlatformTransactionManager.class), () -> noon.plusHours(1), 8, registry);
        assertEquals("DEAD_LETTER", laterDispatcher.deliver(task));
        assertEquals(8, task.getAttemptCount());
        assertEquals("MAX_ATTEMPTS_EXHAUSTED:TIMEOUT", task.getRoutingReason());
        assertNull(task.getNextAttemptAt(), "死信不再排入重试");
        assertEquals(1.0d, registry.counter("notification.delivery.dead_letter", "channel", "WEBHOOK").count());
    }

    @Test
    void writebackFailureAfterExternalAcceptanceKeepsTaskRetryableWithSameIdempotencyKeyAndPartialBroadcastFailureRetries() {
        AlertNotificationDelivery task = task("WEBHOOK");
        task.setDeliveryStatus("FAILED");
        when(mapper.selectList(any())).thenReturn(java.util.List.of(task));
        when(mapper.selectOne(any())).thenReturn(task);
        when(client.sendPayload(eq("WEBHOOK"), anyMap(), eq(task.getIdempotencyKey())))
                .thenReturn(AlertNotificationChannelClient.DeliveryAttempt.delivered("ACCEPTED"));
        // 第一次 retryFailedDeliveries：认领阶段 updateById 返回 1，外送成功后最终写回阶段 updateById 返回 0（抛异常回滚）；
        // 第二次 retryFailedDeliveries：认领阶段与最终写回阶段均返回 1。
        when(mapper.updateById(task)).thenReturn(1, 0, 1, 1);

        Map<String, Object> firstRun = dispatcher(noon).retryFailedDeliveries(1L, 42L, 10);
        assertEquals(0, firstRun.get("delivered"));
        assertEquals(1, firstRun.get("failed"));

        task.setAttemptCount(0);
        task.setDeliveryStatus("FAILED");
        Map<String, Object> secondRun = dispatcher(noon.plusMinutes(1)).retryFailedDeliveries(1L, 42L, 10);
        assertEquals(1, secondRun.get("delivered"));
        verify(client, times(2)).sendPayload("WEBHOOK", Map.of("message", "原始通知"), task.getIdempotencyKey());

        AlertRecord alert = AlertRecord.builder().id(8L).tenantId(1L)
                .alertType(AlertType.ARBITRAGE_OPPORTUNITY).symbol("BTC-USDT")
                .metadata(Map.of("minExchange", "okx", "maxExchange", "binance", "netSpreadPct", 0.12)).build();
        AlertNotificationDelivery broadcast = task("ALERT_BROADCAST");
        broadcast.setNotificationType("ALERT_EVENT");
        broadcast.setUserId(null);
        broadcast.setPayloadJson(JsonUtil.toJson(alert));
        doThrow(new IllegalStateException("broker channel unavailable")).when(realtime).pushArbitrage(any());
        when(mapper.updateById(broadcast)).thenReturn(1);

        assertEquals("FAILED", dispatcher(noon).deliver(broadcast));
        assertEquals(1, broadcast.getAttemptCount());
        assertEquals("DELIVERY_EXCEPTION", broadcast.getRoutingReason());
        assertNotNull(broadcast.getNextAttemptAt());
    }

    @Test
    void quietHoursDeferWithoutSendingOrPermanentlySkipping() {
        AlertNotificationDelivery task = task("EMAIL");
        when(mapper.updateById(task)).thenReturn(1);
        assertEquals("PENDING", dispatcher(noon.withHour(23)).deliver(task));
        assertEquals(noon.toLocalDate().plusDays(1).atTime(7, 0), task.getNextAttemptAt());
        verifyNoInteractions(client);
    }

    @ParameterizedTest
    @ValueSource(longs = {42L, 43L})
    void digestUsesRecipientScopedIdentityAndItsOwnScheduleWithPreSendAccounting(long recipientId) {
        AlertNotificationDelivery task = task("EMAIL");
        task.setNotificationType(AlertNotificationDelivery.TYPE_ALERT_DIGEST);
        task.setIdempotencyKey("alert-digest:2026-09-11");
        task.setUserId(recipientId);
        when(users.selectById(recipientId)).thenReturn(User.builder()
                .id(recipientId).tenantId(1L).username("alice").status(1).build());
        when(mapper.selectOne(any())).thenReturn(task);
        when(mapper.updateById(task)).thenReturn(1);
        when(client.sendPayload(eq("EMAIL"), anyMap(), eq("alert-digest:2026-09-11:t1:u" + recipientId)))
                .thenAnswer(call -> {
                    assertEquals(1, task.getAttemptCount());
                    assertNotNull(task.getClaimToken());
                    return AlertNotificationChannelClient.DeliveryAttempt.delivered("ACCEPTED");
                });

        assertEquals("DELIVERED", dispatcher(noon.withHour(0)).dispatchDigest(task.getId()));

        assertEquals(1, task.getAttemptCount());
        assertNull(task.getClaimToken());
        verify(client).sendPayload(eq("EMAIL"), anyMap(), eq("alert-digest:2026-09-11:t1:u" + recipientId));
    }

    @Test
    void brokerFailureStaysRetryableAndDatabaseFailurePropagates() {
        AlertNotificationDelivery task = task("IN_APP_WEBSOCKET");
        when(mapper.updateById(task)).thenReturn(1, 0);
        when(realtime.pushToUser(eq(1L), eq(42L), any())).thenReturn(false, true);
        assertEquals("FAILED", dispatcher(noon).deliver(task));
        assertThrows(IllegalStateException.class, () -> dispatcher(noon).deliver(task));
    }

    @ParameterizedTest
    @CsvSource({"IN_APP_WEBSOCKET, ALERT", "WEBHOOK, ALERT", "EMAIL, ALERT", "TELEGRAM, ALERT", "EMAIL, ALERT_DIGEST"})
    void tenantChangeSkipsPendingDeliveryForEveryChannel(String channel, String type) {
        AlertNotificationDelivery task = task(channel);
        task.setNotificationType(type);
        when(users.selectById(42L)).thenReturn(User.builder()
                .id(42L).tenantId(2L).username("alice").status(1).build());
        when(mapper.updateById(task)).thenReturn(1);

        if (AlertNotificationDelivery.TYPE_ALERT_DIGEST.equals(type)) {
            when(mapper.selectOne(any())).thenReturn(task);
            assertEquals("SKIPPED", dispatcher(noon).dispatchDigest(task.getId()));
        } else {
            assertEquals("SKIPPED", dispatcher(noon).deliver(task));
        }
        assertEquals("RECIPIENT_SCOPE_CHANGED", task.getRoutingReason());
        assertEquals(0, task.getAttemptCount());
        assertNull(task.getNextAttemptAt());
        verifyNoInteractions(realtime, client);
    }

    @Test
    void accountLookupFailureLeavesDeliveryAvailableForRetry() {
        AlertNotificationDelivery task = task("IN_APP_WEBSOCKET");
        when(users.selectById(42L)).thenThrow(new DataAccessResourceFailureException("account store unavailable"));

        assertThrows(DataAccessResourceFailureException.class, () -> dispatcher(noon).deliver(task));
        assertEquals("PENDING", task.getDeliveryStatus());
        assertEquals(0, task.getAttemptCount());
        verifyNoInteractions(mapper, realtime, client);
    }

    @Test
    void missingHistoricalPayloadCannotProduceInventedRetryMessage() {
        AlertNotificationDelivery task = task("EMAIL");
        task.setPayloadJson(null);
        when(mapper.updateById(task)).thenReturn(1);
        assertEquals("FAILED", dispatcher(noon).deliver(task));
        verifyNoInteractions(client);
    }

    @Test
    void sharedArbitragePushCarriesTheNetSpreadThePipelineWrites() {
        // FR-38：套利分析写 netSpreadPct/grossSpreadPct（百分数），推送曾读不存在的 spreadPct，价差恒为 0
        Map<String, Object> metadata = new java.util.HashMap<>();
        metadata.put("minExchange", "okx");
        metadata.put("maxExchange", "binance");
        metadata.put("minPrice", 100.0);
        metadata.put("maxPrice", 100.4);
        metadata.put("spread", 0.4);
        metadata.put("grossSpreadPct", 0.4);
        metadata.put("netSpreadPct", 0.12);
        AlertRecord alert = AlertRecord.builder().id(6L).tenantId(1L)
                .alertType(AlertType.ARBITRAGE_OPPORTUNITY).symbol("BTC-USDT").metadata(metadata).build();
        AlertNotificationDelivery task = task("ALERT_BROADCAST");
        task.setNotificationType("ALERT_EVENT");
        task.setUserId(alert.getUserId());
        task.setPayloadJson(JsonUtil.toJson(alert));
        when(mapper.updateById(task)).thenReturn(1);
        org.mockito.ArgumentCaptor<com.crypto.common.entity.ArbitrageAlertEvent> pushed =
                org.mockito.ArgumentCaptor.forClass(com.crypto.common.entity.ArbitrageAlertEvent.class);

        dispatcher(noon).deliver(task);

        verify(realtime).pushArbitrage(pushed.capture());
        assertEquals(0, new java.math.BigDecimal("0.0012").compareTo(pushed.getValue().getSpreadPct()));
        assertEquals(0, new java.math.BigDecimal("100.4").compareTo(pushed.getValue().getHighPrice()));
    }

    @Test
    void arbitragePushWithoutSpreadFiguresSendsUnknownNotZero() {
        AlertRecord alert = AlertRecord.builder().id(7L).tenantId(1L)
                .alertType(AlertType.ARBITRAGE_OPPORTUNITY).symbol("BTC-USDT")
                .metadata(Map.of("minExchange", "okx", "maxExchange", "binance")).build();
        AlertNotificationDelivery task = task("ALERT_BROADCAST");
        task.setNotificationType("ALERT_EVENT");
        task.setUserId(alert.getUserId());
        task.setPayloadJson(JsonUtil.toJson(alert));
        when(mapper.updateById(task)).thenReturn(1);
        org.mockito.ArgumentCaptor<com.crypto.common.entity.ArbitrageAlertEvent> pushed =
                org.mockito.ArgumentCaptor.forClass(com.crypto.common.entity.ArbitrageAlertEvent.class);

        dispatcher(noon).deliver(task);

        verify(realtime).pushArbitrage(pushed.capture());
        org.junit.jupiter.api.Assertions.assertNull(pushed.getValue().getSpreadPct());
        org.junit.jupiter.api.Assertions.assertNull(pushed.getValue().getHighPrice());
        org.junit.jupiter.api.Assertions.assertNull(pushed.getValue().getSpread());
    }

    @Test
    void privateArbitrageCannotEscapeToSharedWorkbench() {
        AlertRecord alert = AlertRecord.builder().id(5L).userId(42L).tenantId(1L)
                .alertType(AlertType.ARBITRAGE_OPPORTUNITY).symbol("BTC-USDT")
                .metadata(Map.of("minExchange", "okx", "maxExchange", "binance")).build();
        AlertNotificationDelivery task = task("ALERT_BROADCAST");
        task.setNotificationType("ALERT_EVENT");
        task.setPayloadJson(JsonUtil.toJson(alert));
        when(mapper.updateById(task)).thenReturn(1);
        assertEquals("DELIVERED", dispatcher(noon).deliver(task));

        when(users.selectById(42L)).thenReturn(User.builder()
                .id(42L).tenantId(1L).username("alice").status(0).build());
        task.setDeliveryStatus("PENDING");
        assertEquals("SKIPPED", dispatcher(noon).deliver(task));

        verify(realtime).pushAlert(any());
        verify(realtime, never()).pushArbitrage(any());
    }
}
