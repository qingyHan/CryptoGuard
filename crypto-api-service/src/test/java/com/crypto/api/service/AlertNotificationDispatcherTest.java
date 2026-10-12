package com.crypto.api.service;

import com.crypto.api.entity.AlertNotificationDelivery;
import com.crypto.api.repository.AlertNotificationDeliveryMapper;
import com.crypto.api.port.outbound.RealtimeEventPublisher;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.JsonUtil;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import java.time.LocalDateTime;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class AlertNotificationDispatcherTest {
    private final AlertNotificationDeliveryMapper mapper = mock(AlertNotificationDeliveryMapper.class);
    private final RealtimeEventPublisher realtime = mock(RealtimeEventPublisher.class);
    private final AlertNotificationChannelClient client = mock(AlertNotificationChannelClient.class);
    private final LocalDateTime noon = LocalDateTime.of(2026, 9, 12, 12, 0);

    private AlertNotificationDispatcher dispatcher(LocalDateTime now) {
        return new AlertNotificationDispatcher(mapper, realtime, client,
                mock(PlatformTransactionManager.class), () -> now);
    }

    private AlertNotificationDelivery task(String channel) {
        return AlertNotificationDelivery.builder().id(1L).notificationType("ALERT")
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
    void quietHoursDeferWithoutSendingOrPermanentlySkipping() {
        AlertNotificationDelivery task = task("EMAIL");
        when(mapper.updateById(task)).thenReturn(1);
        assertEquals("PENDING", dispatcher(noon.withHour(23)).deliver(task));
        assertEquals(noon.toLocalDate().plusDays(1).atTime(7, 0), task.getNextAttemptAt());
        verifyNoInteractions(client);
    }

    @Test
    void brokerFailureStaysRetryableAndDatabaseFailurePropagates() {
        AlertNotificationDelivery task = task("IN_APP_WEBSOCKET");
        when(mapper.updateById(task)).thenReturn(1, 0);
        when(realtime.pushToUser(eq("alice"), any())).thenReturn(false, true);
        assertEquals("FAILED", dispatcher(noon).deliver(task));
        assertThrows(IllegalStateException.class, () -> dispatcher(noon).deliver(task));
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
    void privateArbitrageCannotEscapeToSharedWorkbench() {
        AlertRecord alert = AlertRecord.builder().id(5L).userId(42L).tenantId(1L)
                .alertType(AlertType.ARBITRAGE_OPPORTUNITY).symbol("BTC-USDT")
                .metadata(Map.of("minExchange", "okx", "maxExchange", "binance")).build();
        AlertNotificationDelivery task = task("ALERT_BROADCAST");
        task.setNotificationType("ALERT_EVENT");
        task.setPayloadJson(JsonUtil.toJson(alert));
        when(mapper.updateById(task)).thenReturn(1);
        assertEquals("DELIVERED", dispatcher(noon).deliver(task));
        verify(realtime).pushAlert(any());
        verify(realtime, never()).pushArbitrage(any());
    }
}
