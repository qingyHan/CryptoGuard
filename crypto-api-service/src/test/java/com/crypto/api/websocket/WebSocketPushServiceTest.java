package com.crypto.api.websocket;

import com.crypto.api.dto.AlertRealtimeView;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.JsonUtil;
import com.crypto.common.market.QuoteAvailability;
import com.crypto.api.listener.RedisMessageListener;
import com.crypto.api.service.MarketDataService;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WebSocketPushServiceTest {

    @Test
    void redisPriceSnapshotKeepsTrustQualificationThroughWebSocket() {
        SimpMessagingTemplate messagingTemplate = mock(SimpMessagingTemplate.class);
        var service = new WebSocketPushService(messagingTemplate);
        var listener = new RedisMessageListener(
                mock(org.springframework.data.redis.listener.RedisMessageListenerContainer.class), service,
                mock(MarketDataService.class));
        Map<String, Object> payload = Map.of("symbol", "BTC-USDT", "price", 100,
                "sourceRollingTrust", Map.of("okx", Map.of("status", "STALE", "effectiveFactor", 1)));
        var message = mock(org.springframework.data.redis.connection.Message.class);
        when(message.getChannel()).thenReturn("crypto:price".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        when(message.getBody()).thenReturn(JsonUtil.toJson(payload).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        listener.onMessage(message, null);
        verify(messagingTemplate).convertAndSend("/topic/price/BTC-USDT", (Object) payload);
    }

    @Test
    void snapshotWithdrawalAndRecoveryAreAllForwardedAndInvalidateReadCaches() {
        var messaging = mock(SimpMessagingTemplate.class);
        var market = mock(MarketDataService.class);
        var listener = new RedisMessageListener(
                mock(org.springframework.data.redis.listener.RedisMessageListenerContainer.class),
                new WebSocketPushService(messaging), market);
        long generation = System.currentTimeMillis();
        var available = Map.<String, Object>of("symbol", "BTC-USDT", "price", 100,
                "availability", "AVAILABLE", "generatedAt", generation, "validUntil", generation + 60_000);
        var withdrawn = Map.<String, Object>of("symbol", "BTC-USDT",
                "availability", "UNAVAILABLE", "generatedAt", generation + 1);
        var recovered = Map.<String, Object>of("symbol", "BTC-USDT", "price", 101,
                "availability", "AVAILABLE", "generatedAt", generation + 2, "validUntil", generation + 60_000);
        for (var payload : java.util.List.of(available, withdrawn, recovered)) {
            var message = mock(org.springframework.data.redis.connection.Message.class);
            when(message.getChannel()).thenReturn("crypto:price".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            when(message.getBody()).thenReturn(JsonUtil.toJson(payload).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            listener.onMessage(message, null);
        }
        verify(messaging).convertAndSend("/topic/price/BTC-USDT", (Object) available);
        verify(messaging).convertAndSend("/topic/price/BTC-USDT", (Object) withdrawn);
        verify(messaging).convertAndSend("/topic/price/BTC-USDT", (Object) recovered);
        verify(market, org.mockito.Mockito.times(2)).onRealtimeQuoteChanged("BTC-USDT", QuoteAvailability.AVAILABLE);
        verify(market).onRealtimeQuoteChanged("BTC-USDT", QuoteAvailability.UNAVAILABLE);
    }

    @Test
    void privateAlertUsesUserDestinationAndRedactsStorageFields() {
        SimpMessagingTemplate messagingTemplate = mock(SimpMessagingTemplate.class);
        WebSocketPushService service = new WebSocketPushService(messagingTemplate);
        AlertRecord alert = AlertRecord.builder()
                .id(17L)
                .alertId("alert-17")
                .alertType(AlertType.PRICE_SPIKE)
                .symbol("BTC-USDT")
                .severity(AlertSeverity.HIGH)
                .triggerTime(LocalDateTime.of(2026, 8, 31, 1, 2, 3))
                .message("price moved")
                .tenantId(42L)
                .userId(99L)
                .strategyId(7L)
                .isRead(Boolean.TRUE)
                .metadata(Map.of("source", "test"))
                .build();

        service.pushAlert(alert);

        var destination = org.mockito.ArgumentCaptor.forClass(String.class);
        var payload = org.mockito.ArgumentCaptor.forClass(Object.class);
        verify(messagingTemplate).convertAndSend(destination.capture(), payload.capture());
        assertEquals("/topic/tenant/42/user/99/alerts", destination.getValue());
        AlertRealtimeView view = assertInstanceOf(AlertRealtimeView.class, payload.getValue());
        assertEquals(17L, view.id());
        assertEquals("BTC-USDT", view.symbol());
        // FR-11：推送带 strategyId，前端可按策略统计触发
        assertEquals(7L, view.strategyId());
        assertNull(view.routingChannel());
        assertFalse(payload.getValue().toString().contains("tenantId"));
        assertFalse(payload.getValue().toString().contains("userId"));
    }

    @Test
    void briefPushFailureIsCountedAndRaised() {
        // FR-34：简报推送失败曾被吞掉，与告警推送不一致，调用方无从得知
        SimpMessagingTemplate messagingTemplate = mock(SimpMessagingTemplate.class);
        WebSocketPushService service = new WebSocketPushService(messagingTemplate);
        var meters = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        service.setMeterRegistry(meters);
        org.mockito.Mockito.doThrow(new org.springframework.messaging.MessageDeliveryException("broker down"))
                .when(messagingTemplate).convertAndSend(org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.any(Object.class));

        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> service.pushAlertBrief(1L, 2L, Map.of("alertId", "a-1")));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> service.pushDqIncident(Map.of("type", "DQ_INCIDENT")));
        assertEquals(1.0, meters.counter("websocket.push.failures", "topic", "alert-brief").count());
        assertEquals(1.0, meters.counter("websocket.push.failures", "topic", "dq-incident").count());
    }

    @Test
    void publicAlertKeepsPublicDestination() {
        SimpMessagingTemplate messagingTemplate = mock(SimpMessagingTemplate.class);
        WebSocketPushService service = new WebSocketPushService(messagingTemplate);

        service.pushAlert(AlertRecord.builder().alertId("public").symbol("ETH-USDT").build());

        verify(messagingTemplate).convertAndSend(eq("/topic/alerts"), org.mockito.ArgumentMatchers.any(AlertRealtimeView.class));
    }
}
