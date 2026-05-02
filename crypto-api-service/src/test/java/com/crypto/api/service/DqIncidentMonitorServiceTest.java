package com.crypto.api.service;

import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.api.websocket.WebSocketPushService;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.longThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DqIncidentMonitorServiceTest {

    @SuppressWarnings("unchecked")
    @Test
    void evaluateCurrentIncidentShouldStayPassWhenQuarantineIsStable() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        RedisTemplate<String, Object> redisTemplate = mock(RedisTemplate.class);
        ValueOperations<String, Object> valueOperations = mock(ValueOperations.class);
        ListOperations<String, Object> listOperations = mock(ListOperations.class);
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        when(clickHouseRepository.queryDqQuarantineSummaryByRecentMinutes(15)).thenReturn(Map.of(
                "recent_quarantined", 1L,
                "affected_symbols", 1L,
                "affected_sources", 1L,
                "avg_rejected_dq_score", 0.55d));
        when(clickHouseRepository.queryDqQuarantineReasonSummaryByRecentMinutes(15, 3)).thenReturn(List.of(
                Map.of("reason_code", "LOW_DQ_SCORE", "rejected_count", 1L)));
        when(clickHouseRepository.queryDqQuarantineExchangeSummary(15, 3)).thenReturn(List.of(
                Map.of("exchange", "OKX", "rejected_count", 1L)));
        when(clickHouseRepository.queryDqQuarantineSymbolSummaryByRecentMinutes(15, "OKX", 3)).thenReturn(List.of(
                Map.of("std_symbol", "BTC-USDT", "rejected_count", 1L)));
        when(valueOperations.get("monitor:source:health:global")).thenReturn(Map.of(
                "globalCoverage", 0.95d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 10,
                "degradedSymbols", 0,
                "activeSymbols", 10,
                "status", "HEALTHY"));

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, redisTemplate, webSocketPushService, scheduledJobCoordinator);
        ReflectionTestUtils.setField(service, "dqIncidentWindowMinutes", 15);
        ReflectionTestUtils.setField(service, "dqIncidentWarningCount", 5L);
        ReflectionTestUtils.setField(service, "dqIncidentAlertCount", 20L);
        ReflectionTestUtils.setField(service, "dqRemediationEnabled", true);
        ReflectionTestUtils.setField(service, "dqRemediationHoldMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationSymbolLimit", 3);
        ReflectionTestUtils.setField(service, "dqRemediationAuditLimit", 50);

        DqIncidentMonitorService.DqIncidentSnapshot snapshot = service.evaluateCurrentIncident();

        assertEquals("PASS", snapshot.status());
        assertEquals("CLOSED", snapshot.lifecycleStatus());
        assertFalse(snapshot.escalated());
        assertEquals("HEALTHY", snapshot.sourceHealthStatus());
        assertEquals("LOW_DQ_SCORE", snapshot.topReasonCode());
        assertEquals("OKX", snapshot.topExchange());
    }

    @SuppressWarnings("unchecked")
    @Test
    void refreshShouldBroadcastWhenQuarantineBurstAndSourceDegraded() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        RedisTemplate<String, Object> redisTemplate = mock(RedisTemplate.class);
        ValueOperations<String, Object> valueOperations = mock(ValueOperations.class);
        ListOperations<String, Object> listOperations = mock(ListOperations.class);
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        when(clickHouseRepository.queryDqQuarantineSummaryByRecentMinutes(15)).thenReturn(Map.of(
                "recent_quarantined", 23L,
                "affected_symbols", 4L,
                "affected_sources", 2L,
                "avg_rejected_dq_score", 0.28d,
                "min_rejected_dq_score", 0.05d));
        when(clickHouseRepository.queryDqQuarantineReasonSummaryByRecentMinutes(15, 3)).thenReturn(List.of(
                Map.of("reason_code", "INVALID_PRICE", "rejected_count", 12L)));
        when(clickHouseRepository.queryDqQuarantineExchangeSummary(15, 3)).thenReturn(List.of(
                Map.of("exchange", "Bybit", "rejected_count", 14L)));
        when(clickHouseRepository.queryDqQuarantineSymbolSummaryByRecentMinutes(15, "BYBIT", 3)).thenReturn(List.of(
                Map.of("std_symbol", "BTC-USDT", "rejected_count", 8L),
                Map.of("std_symbol", "ETH-USDT", "rejected_count", 6L),
                Map.of("std_symbol", "SOL-USDT", "rejected_count", 5L)));
        when(valueOperations.get("monitor:source:health:global")).thenReturn(Map.of(
                "globalCoverage", 0.61d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 6,
                "degradedSymbols", 4,
                "activeSymbols", 10,
                "status", "DEGRADED"));

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, redisTemplate, webSocketPushService, scheduledJobCoordinator);
        ReflectionTestUtils.setField(service, "dqIncidentWindowMinutes", 15);
        ReflectionTestUtils.setField(service, "dqIncidentWarningCount", 5L);
        ReflectionTestUtils.setField(service, "dqIncidentAlertCount", 20L);
        ReflectionTestUtils.setField(service, "dqIncidentBroadcastCooldownMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationEnabled", true);
        ReflectionTestUtils.setField(service, "dqRemediationHoldMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationSymbolLimit", 3);
        ReflectionTestUtils.setField(service, "dqRemediationAuditLimit", 50);

        service.refreshInternal();

        DqIncidentMonitorService.DqIncidentSnapshot snapshot = service.getCurrentSnapshot();
        assertEquals("ALERT", snapshot.status());
        assertEquals("MITIGATING", snapshot.lifecycleStatus());
        assertTrue(snapshot.operatorActionRequired());
        assertTrue(snapshot.escalated());
        assertEquals("Bybit", snapshot.topExchange());
        assertEquals("INVALID_PRICE", snapshot.topReasonCode());
        DqIncidentMonitorService.DqRemediationPlan remediationPlan = service.getCurrentRemediationPlan();
        assertTrue(remediationPlan.active());
        assertTrue(remediationPlan.forceLoadShedding());
        assertEquals("BYBIT", remediationPlan.exchange());
        assertTrue(remediationPlan.pauseExchange());
        assertEquals("EXCHANGE", remediationPlan.scope());
        assertEquals(List.of("BTC-USDT", "ETH-USDT", "SOL-USDT"), remediationPlan.suppressedSymbols());
        verify(valueOperations).set(eq("monitor:dq:incident:current"), any(Map.class), eq(10L), eq(java.util.concurrent.TimeUnit.MINUTES));
        verify(valueOperations).set(eq("control:collector:dq:remediation:current"), any(Map.class), eq(300000L), eq(java.util.concurrent.TimeUnit.MILLISECONDS));
        verify(listOperations).leftPush(eq("monitor:dq:remediation:audit"), any(Map.class));
        verify(listOperations).leftPush(eq("monitor:dq:incident:lifecycle:audit"), any(Map.class));
        verify(listOperations).trim("monitor:dq:remediation:audit", 0, 49);
        verify(listOperations).trim("monitor:dq:incident:lifecycle:audit", 0, 49);
        verify(webSocketPushService).pushDqIncident(any(Map.class));
        verify(webSocketPushService).broadcastSystemMessage(any(Map.class));
    }

    @SuppressWarnings("unchecked")
    @Test
    void refreshShouldNotBroadcastRepeatedPassSnapshot() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        RedisTemplate<String, Object> redisTemplate = mock(RedisTemplate.class);
        ValueOperations<String, Object> valueOperations = mock(ValueOperations.class);
        ListOperations<String, Object> listOperations = mock(ListOperations.class);
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        when(clickHouseRepository.queryDqQuarantineSummaryByRecentMinutes(15)).thenReturn(Map.of(
                "recent_quarantined", 0L,
                "affected_symbols", 0L,
                "affected_sources", 0L));
        when(clickHouseRepository.queryDqQuarantineReasonSummaryByRecentMinutes(15, 3)).thenReturn(List.of());
        when(clickHouseRepository.queryDqQuarantineExchangeSummary(15, 3)).thenReturn(List.of());
        when(valueOperations.get("monitor:source:health:global")).thenReturn(Map.of(
                "globalCoverage", 0.98d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 10,
                "degradedSymbols", 0,
                "activeSymbols", 10,
                "status", "HEALTHY"));

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, redisTemplate, webSocketPushService, scheduledJobCoordinator);
        ReflectionTestUtils.setField(service, "dqIncidentWindowMinutes", 15);
        ReflectionTestUtils.setField(service, "dqIncidentWarningCount", 5L);
        ReflectionTestUtils.setField(service, "dqIncidentAlertCount", 20L);
        ReflectionTestUtils.setField(service, "dqRemediationEnabled", true);
        ReflectionTestUtils.setField(service, "dqRemediationHoldMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationSymbolLimit", 3);
        ReflectionTestUtils.setField(service, "dqRemediationAuditLimit", 50);

        service.refreshInternal();
        service.refreshInternal();

        verify(webSocketPushService, never()).broadcastSystemMessage(any(Map.class));
    }

    @SuppressWarnings("unchecked")
    @Test
    void buildRemediationPlanShouldSuppressLowDqScoreBeforeBurstThreshold() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        RedisTemplate<String, Object> redisTemplate = mock(RedisTemplate.class);
        ValueOperations<String, Object> valueOperations = mock(ValueOperations.class);
        ListOperations<String, Object> listOperations = mock(ListOperations.class);
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        when(clickHouseRepository.queryDqQuarantineSummaryByRecentMinutes(15)).thenReturn(Map.of(
                "recent_quarantined", 2L,
                "affected_symbols", 1L,
                "affected_sources", 1L,
                "avg_rejected_dq_score", 0.21d,
                "min_rejected_dq_score", 0.08d));
        when(clickHouseRepository.queryDqQuarantineReasonSummaryByRecentMinutes(15, 3)).thenReturn(List.of(
                Map.of("reason_code", "LOW_DQ_SCORE", "rejected_count", 2L)));
        when(clickHouseRepository.queryDqQuarantineExchangeSummary(15, 3)).thenReturn(List.of(
                Map.of("exchange", "OKX", "rejected_count", 2L)));
        when(clickHouseRepository.queryDqQuarantineSymbolSummaryByRecentMinutes(15, "OKX", 3)).thenReturn(List.of(
                Map.of("std_symbol", "BTC-USDT", "rejected_count", 2L)));
        when(valueOperations.get("monitor:source:health:global")).thenReturn(Map.of(
                "globalCoverage", 0.96d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 10,
                "degradedSymbols", 0,
                "activeSymbols", 10,
                "status", "HEALTHY"));

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, redisTemplate, webSocketPushService, scheduledJobCoordinator);
        ReflectionTestUtils.setField(service, "dqIncidentWindowMinutes", 15);
        ReflectionTestUtils.setField(service, "dqIncidentWarningCount", 5L);
        ReflectionTestUtils.setField(service, "dqIncidentAlertCount", 20L);
        ReflectionTestUtils.setField(service, "dqRemediationEnabled", true);
        ReflectionTestUtils.setField(service, "dqRemediationHoldMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationSymbolLimit", 3);
        ReflectionTestUtils.setField(service, "dqRemediationScoreSuppressionThreshold", 0.35d);
        ReflectionTestUtils.setField(service, "dqRemediationRecoveryCooldownMs", 120_000L);

        service.refreshInternal();
        DqIncidentMonitorService.DqIncidentSnapshot snapshot = service.getCurrentSnapshot();
        DqIncidentMonitorService.DqRemediationPlan plan = service.getCurrentRemediationPlan();
        Map<String, Object> gapReport = service.getCurrentGapReport();

        assertEquals("PASS", snapshot.status());
        assertTrue(plan.active());
        assertEquals("SUPPRESS_SYMBOLS", plan.action());
        assertEquals(List.of("BTC-USDT"), plan.suppressedSymbols());
        assertTrue(plan.reason().contains("lowDqScore=0.08"));
        assertEquals(true, gapReport.get("replayRecommended"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void manualOverrideShouldTakePrecedenceOverAutoPlan() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        RedisTemplate<String, Object> redisTemplate = mock(RedisTemplate.class);
        ValueOperations<String, Object> valueOperations = mock(ValueOperations.class);
        ListOperations<String, Object> listOperations = mock(ListOperations.class);
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        when(clickHouseRepository.queryDqQuarantineSummaryByRecentMinutes(15)).thenReturn(Map.of(
                "recent_quarantined", 9L,
                "affected_symbols", 2L,
                "affected_sources", 1L,
                "avg_rejected_dq_score", 0.31d));
        when(clickHouseRepository.queryDqQuarantineReasonSummaryByRecentMinutes(15, 3)).thenReturn(List.of(
                Map.of("reason_code", "LOW_DQ_SCORE", "rejected_count", 9L)));
        when(clickHouseRepository.queryDqQuarantineExchangeSummary(15, 3)).thenReturn(List.of(
                Map.of("exchange", "OKX", "rejected_count", 9L)));
        when(clickHouseRepository.queryDqQuarantineSymbolSummaryByRecentMinutes(15, "OKX", 3)).thenReturn(List.of(
                Map.of("std_symbol", "BTC-USDT", "rejected_count", 6L)));
        when(valueOperations.get("monitor:source:health:global")).thenReturn(Map.of(
                "globalCoverage", 0.74d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 9,
                "degradedSymbols", 1,
                "activeSymbols", 10,
                "status", "DEGRADED"));

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, redisTemplate, webSocketPushService, scheduledJobCoordinator);
        ReflectionTestUtils.setField(service, "dqIncidentWindowMinutes", 15);
        ReflectionTestUtils.setField(service, "dqIncidentWarningCount", 5L);
        ReflectionTestUtils.setField(service, "dqIncidentAlertCount", 20L);
        ReflectionTestUtils.setField(service, "dqRemediationEnabled", true);
        ReflectionTestUtils.setField(service, "dqRemediationHoldMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationSymbolLimit", 3);
        ReflectionTestUtils.setField(service, "dqRemediationAuditLimit", 50);
        ReflectionTestUtils.setField(service, "dqManualOverrideAuditLimit", 50);
        ReflectionTestUtils.setField(service, "dqManualOverrideMaxHoldMs", 21_600_000L);
        ReflectionTestUtils.setField(service, "dqIncidentAckAuditLimit", 50);
        ReflectionTestUtils.setField(service, "dqIncidentAckTtlMs", 14_400_000L);

        service.refreshInternal();
        DqIncidentMonitorService.DqManualOverrideSnapshot override = service.applyManualOverride(
                new DqIncidentMonitorService.DqManualOverrideCommand(
                        "ops-amy",
                        "manual containment",
                        "INC-42",
                        "OKX",
                        List.of("BTC-USDT"),
                        true,
                        false,
                        300_000L));

        assertTrue(override.active());
        assertEquals("OKX", override.exchange());
        assertEquals("ops-amy", override.operator());
        DqIncidentMonitorService.DqRemediationPlan remediationPlan = service.getCurrentRemediationPlan();
        assertTrue(remediationPlan.active());
        assertEquals("REDUCE_LOAD_AND_SUPPRESS_SYMBOLS", remediationPlan.action());
        assertTrue(remediationPlan.reason().contains("manualOverride"));
        verify(valueOperations).set(eq("control:collector:dq:remediation:manual"), any(Map.class), anyLong(), eq(java.util.concurrent.TimeUnit.MILLISECONDS));
        verify(listOperations).leftPush(eq("monitor:dq:remediation:manual:audit"), any(Map.class));
    }

    @SuppressWarnings("unchecked")
    @Test
    void acknowledgeIncidentShouldPersistAcknowledgementAudit() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        RedisTemplate<String, Object> redisTemplate = mock(RedisTemplate.class);
        ValueOperations<String, Object> valueOperations = mock(ValueOperations.class);
        ListOperations<String, Object> listOperations = mock(ListOperations.class);
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        when(clickHouseRepository.queryDqQuarantineSummaryByRecentMinutes(15)).thenReturn(Map.of(
                "recent_quarantined", 21L,
                "affected_symbols", 3L,
                "affected_sources", 2L,
                "avg_rejected_dq_score", 0.28d));
        when(clickHouseRepository.queryDqQuarantineReasonSummaryByRecentMinutes(15, 3)).thenReturn(List.of(
                Map.of("reason_code", "INVALID_PRICE", "rejected_count", 11L)));
        when(clickHouseRepository.queryDqQuarantineExchangeSummary(15, 3)).thenReturn(List.of(
                Map.of("exchange", "Bybit", "rejected_count", 14L)));
        when(clickHouseRepository.queryDqQuarantineSymbolSummaryByRecentMinutes(15, "BYBIT", 3)).thenReturn(List.of(
                Map.of("std_symbol", "BTC-USDT", "rejected_count", 8L)));
        when(valueOperations.get("monitor:source:health:global")).thenReturn(Map.of(
                "globalCoverage", 0.61d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 6,
                "degradedSymbols", 4,
                "activeSymbols", 10,
                "status", "DEGRADED"));

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, redisTemplate, webSocketPushService, scheduledJobCoordinator);
        ReflectionTestUtils.setField(service, "dqIncidentWindowMinutes", 15);
        ReflectionTestUtils.setField(service, "dqIncidentWarningCount", 5L);
        ReflectionTestUtils.setField(service, "dqIncidentAlertCount", 20L);
        ReflectionTestUtils.setField(service, "dqRemediationEnabled", true);
        ReflectionTestUtils.setField(service, "dqRemediationHoldMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationSymbolLimit", 3);
        ReflectionTestUtils.setField(service, "dqRemediationAuditLimit", 50);
        ReflectionTestUtils.setField(service, "dqIncidentAckAuditLimit", 50);
        ReflectionTestUtils.setField(service, "dqIncidentAckTtlMs", 14_400_000L);
        ReflectionTestUtils.setField(service, "dqManualOverrideAuditLimit", 50);
        ReflectionTestUtils.setField(service, "dqManualOverrideMaxHoldMs", 21_600_000L);

        service.refreshInternal();
        DqIncidentMonitorService.DqIncidentAcknowledgement acknowledgement = service.acknowledgeIncident(
                new DqIncidentMonitorService.DqIncidentAckCommand(
                        "ops-bob",
                        "triaged and tracking source fallback",
                        "INC-43",
                        600_000L));

        assertTrue(acknowledgement.active());
        assertEquals("ops-bob", acknowledgement.operator());
        assertEquals("ALERT", acknowledgement.incidentStatus());
        assertFalse(service.getCurrentSnapshot().operatorActionRequired());
        verify(valueOperations).set(eq("monitor:dq:incident:ack:current"), any(Map.class),
                longThat(ttl -> ttl > 0L && ttl <= 600000L), eq(java.util.concurrent.TimeUnit.MILLISECONDS));
        verify(listOperations).leftPush(eq("monitor:dq:incident:ack:audit"), any(Map.class));
    }
}
