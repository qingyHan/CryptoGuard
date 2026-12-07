package com.crypto.api.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.crypto.api.repository.ClickHouseMonitoringTrends;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.api.websocket.WebSocketPushService;
import com.crypto.api.testsupport.RedisStringCommandStub;
import org.springframework.data.redis.core.RedisCallback;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.longThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DqIncidentMonitorServiceTest {
    private final PrometheusMeterRegistry evidenceMetrics = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);

    @ParameterizedTest
    @ValueSource(strings = {"monitor:dq:incident:current", "control:collector:dq:remediation:current", "monitor:dq:gap-report:current"})
    void publicWritesCannotReportSuccessWhenAssociatedStateIsOnlyPartiallyPersisted(String failedKey) {
        for (String operation : List.of("apply", "release", "ack")) {
            var redis = RedisStringCommandStub.create();
            var values = redis.template().opsForValue();
            when(redis.template().opsForList()).thenReturn(listOperations());
            if (failedKey.startsWith("control:")) {
                doThrow(new IllegalStateException("synthetic private storage failure")).when(values).set(eq(failedKey), anyString());
            } else {
                doThrow(new IllegalStateException("synthetic private storage failure")).when(values)
                        .set(eq(failedKey), anyString(), eq(10L), eq(TimeUnit.MINUTES));
            }
            var repository = mock(ClickHouseRepository.class);
            when(repository.queryDqQuarantineSummaryByRecentMinutes(anyInt())).thenReturn(Map.of());
            var sources = mock(SourceHealthEvidenceService.class);
            when(sources.getSourceHealth(null)).thenReturn(Map.of("available", false));
            var service = new DqIncidentMonitorService(repository, redis.template(), sources,
                    mock(WebSocketPushService.class), mock(ScheduledJobCoordinator.class), evidenceMetrics);
            var failure = org.junit.jupiter.api.Assertions.assertThrows(com.crypto.api.exception.BusinessException.class, () -> {
                switch (operation) {
                    case "apply" -> service.applyManualOverride(new DqIncidentMonitorService.DqManualOverrideCommand(
                            "ops", "synthetic request", "CASE-1", "BINANCE", List.of("BTC-USDT"), true, false, 60_000L));
                    case "release" -> service.releaseManualOverride(new DqIncidentMonitorService.DqManualReleaseCommand(
                            "ops", "synthetic release", "CASE-1"));
                    case "ack" -> service.acknowledgeIncident(new DqIncidentMonitorService.DqIncidentAckCommand(
                            "ops", "synthetic acknowledgement", "CASE-1", 60_000L));
                    default -> throw new AssertionError(operation);
                }
            });
            assertEquals(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, failure.getHttpStatus());
            assertTrue(failure.getMessage().contains("可能已生效"));
            assertFalse(failure.getMessage().contains("private storage"));
            org.junit.jupiter.api.Assertions.assertNotNull(values.get(operation.equals("ack")
                    ? "monitor:dq:incident:ack:current" : "control:collector:dq:remediation:manual"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"control:collector:dq:remediation:manual", "monitor:dq:incident:ack:current"})
    void failedOwnershipRestoreRemainsAFailureAndCanBeRetried(String key) {
        StringRedisTemplate redis = stringRedisTemplate();
        var values = valueOperations();
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(key)).thenThrow(new IllegalStateException("synthetic unavailable state"))
                .thenReturn(key.endsWith("manual")
                        ? com.crypto.common.control.DqControlStateJson.write(DqIncidentMonitorService.DqManualOverrideSnapshot.inactive("released").toMap())
                        : com.crypto.common.control.DqControlStateJson.write(DqIncidentMonitorService.DqIncidentAcknowledgement.inactive("released").toMap()));
        var service = new DqIncidentMonitorService(mock(ClickHouseRepository.class), redis,
                mock(SourceHealthEvidenceService.class), mock(WebSocketPushService.class), mock(ScheduledJobCoordinator.class), evidenceMetrics);
        java.util.function.BooleanSupplier active = key.endsWith("manual")
                ? () -> service.getCurrentManualOverride().active()
                : () -> service.getCurrentAcknowledgement().active();
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, active::getAsBoolean);
        assertFalse(active.getAsBoolean());
    }

    @Test
    void independentlyMeasuredZeroScoreIsAWatchSignalEvenWhileSourceCoverageWarmsUp() {
        ClickHouseRepository repository = mock(ClickHouseRepository.class);
        when(repository.queryDqQuarantineSummaryByRecentMinutes(15)).thenReturn(Map.of(
                "recent_quarantined", 1L, "affected_symbols", 1L, "affected_sources", 1L,
                "min_rejected_dq_score", 0.0d, "avg_rejected_dq_score", 0.0d));
        SourceHealthEvidenceService sources = mock(SourceHealthEvidenceService.class);
        when(sources.getSourceHealth(null)).thenReturn(Map.of("available", true, "status", "STARTING"));
        var service = new DqIncidentMonitorService(repository, stringRedisTemplate(), sources,
                mock(WebSocketPushService.class), mock(ScheduledJobCoordinator.class), evidenceMetrics);
        var snapshot = service.evaluateCurrentIncident();
        assertEquals("WATCH", snapshot.status());
        assertEquals(0.0d, snapshot.minRejectedDqScore());
        assertEvidenceReadFailures(0, 0, 0);
        assertTrue(snapshot.reasons().contains("lowDqScore=0.0"));
        assertNull(snapshot.sourceGlobalCoverage());
    }

    @Test
    void commandsWithoutOperatorOrNoteAreRejectedInsteadOfFilledWithPlaceholders() {
        // FR-29/FR-46：服务端曾把空操作人、空原因回落为 manual-operator、manual-remediation-override
        DqIncidentMonitorService service = new DqIncidentMonitorService(
                mock(ClickHouseRepository.class), stringRedisTemplate(), mock(SourceHealthEvidenceService.class),
                mock(WebSocketPushService.class), mock(ScheduledJobCoordinator.class), evidenceMetrics);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> service.applyManualOverride(
                new DqIncidentMonitorService.DqManualOverrideCommand(
                        " ", "containment", "INC-1", "OKX", List.of("BTC-USDT"), false, false, 60_000L)));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> service.releaseManualOverride(
                new DqIncidentMonitorService.DqManualReleaseCommand("ops-amy", "", "")));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> service.acknowledgeIncident(
                new DqIncidentMonitorService.DqIncidentAckCommand(null, "triaged", "", 60_000L)));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> service.applyManualOverride(
                new DqIncidentMonitorService.DqManualOverrideCommand(
                        "ops-amy", "containment", "INC-1", "", List.of(), false, true, 60_000L)));
    }

    @Test
    void unavailableSourceSnapshotCannotProduceStableIncident() {
        ClickHouseRepository repository = mock(ClickHouseRepository.class);
        when(repository.queryDqQuarantineSummaryByRecentMinutes(15)).thenReturn(Map.of());
        when(repository.queryDqQuarantineReasonSummaryByRecentMinutes(15, 3)).thenReturn(List.of());
        when(repository.queryDqQuarantineExchangeSummary(15, 3)).thenReturn(List.of());
        SourceHealthEvidenceService sources = mock(SourceHealthEvidenceService.class);
        when(sources.getSourceHealth(null)).thenReturn(Map.of(
                "available", false, "status", "UNKNOWN", "globalCoverage", 1.0,
                "activeSymbols", 10, "degradedSymbols", 0));
        DqIncidentMonitorService service = new DqIncidentMonitorService(
                repository, stringRedisTemplate(), sources, mock(WebSocketPushService.class),
                mock(ScheduledJobCoordinator.class), evidenceMetrics);
        var snapshot = service.evaluateCurrentIncident();
        assertEquals("UNKNOWN", snapshot.status());
        assertEquals("EVIDENCE_UNAVAILABLE", snapshot.topReasonCode());
        assertEvidenceReadFailures(0, 0, 0);
    }

    @ParameterizedTest
    @ValueSource(longs = {0L, 20L})
    void warmingSourceCoverageCannotDeclareStableOrHideKnownQuarantineBurst(long quarantined) {
        ClickHouseRepository repository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sources = mock(SourceHealthEvidenceService.class);
        when(repository.queryDqQuarantineSummaryByRecentMinutes(15)).thenReturn(Map.of(
                "recent_quarantined", quarantined, "affected_symbols", 0L, "affected_sources", 0L));
        when(sources.getSourceHealth(null)).thenReturn(Map.of(
                "available", true, "status", "STARTING", "activeSymbols", 0,
                "degradedSymbols", 0, "healthySymbols", 0, "minHealthyCoverage", 0.666d));
        DqIncidentMonitorService service = new DqIncidentMonitorService(repository, stringRedisTemplate(), sources,
                mock(WebSocketPushService.class), mock(ScheduledJobCoordinator.class), evidenceMetrics);

        var snapshot = service.evaluateCurrentIncident();

        assertEquals(quarantined == 0 ? "STARTING" : "ALERT", snapshot.status());
        assertEquals(quarantined > 0, snapshot.escalated());
        assertNull(snapshot.sourceGlobalCoverage());
        assertEquals(quarantined, snapshot.recentQuarantinedEvents());
        assertFalse(snapshot.reasons().contains("stable"));
    }

    @Test
    void failedSourceReadDoesNotDiscardAnIndependentlyKnownQuarantineAlert() {
        ClickHouseRepository repository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sources = mock(SourceHealthEvidenceService.class);
        when(repository.queryDqQuarantineSummaryByRecentMinutes(15)).thenReturn(Map.of(
                "recent_quarantined", 20L, "affected_symbols", 1L, "affected_sources", 1L));
        when(sources.getSourceHealth(null)).thenThrow(new IllegalStateException(SENSITIVE_FAILURE));
        DqIncidentMonitorService service = new DqIncidentMonitorService(repository, stringRedisTemplate(), sources,
                mock(WebSocketPushService.class), mock(ScheduledJobCoordinator.class), evidenceMetrics);

        var snapshot = service.evaluateCurrentIncident();

        assertEquals("ALERT", snapshot.status());
        assertEquals(20L, snapshot.recentQuarantinedEvents());
        assertNull(snapshot.sourceGlobalCoverage());
        assertTrue(snapshot.reasons().contains("sourceEvidence=unavailable"));
        assertEvidenceReadFailures(0, 1, 0);
    }
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    private static final String SENSITIVE_FAILURE =
            "SELECT * FROM dq_primary WHERE token='must-not-log' AND payload='{secret}'";

    @Test
    void refreshShouldReturnFalseAndAvoidSideEffectsWhenCoordinatorSkips() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sourceHealthEvidenceService = mock(SourceHealthEvidenceService.class);
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(scheduledJobCoordinator.run(eq("dq-incident-monitor"), any(Runnable.class))).thenReturn(false);

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, stringRedisTemplate, sourceHealthEvidenceService, webSocketPushService,
                scheduledJobCoordinator, evidenceMetrics);

        boolean executed = service.refresh();

        assertFalse(executed);
        assertEquals("STARTING", service.getCurrentSnapshot().status());
        verify(scheduledJobCoordinator).run(eq("dq-incident-monitor"), any(Runnable.class));
        verifyNoInteractions(clickHouseRepository, sourceHealthEvidenceService, webSocketPushService);
    }

    @Test
    void refreshShouldReturnTrueAndExecuteOnlyThroughCoordinator() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sourceHealthEvidenceService = mock(SourceHealthEvidenceService.class);
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ValueOperations<String, String> stringValueOperations = valueOperations();
        ListOperations<String, String> stringListOperations = listOperations();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        when(stringRedisTemplate.opsForList()).thenReturn(stringListOperations);
        when(scheduledJobCoordinator.run(eq("dq-incident-monitor"), any(Runnable.class))).thenAnswer(invocation -> {
            Runnable action = invocation.getArgument(1, Runnable.class);
            action.run();
            return true;
        });
        when(clickHouseRepository.queryDqQuarantineSummaryByRecentMinutes(15)).thenReturn(Map.of(
                "recent_quarantined", 0L,
                "affected_symbols", 0L,
                "affected_sources", 0L));
        when(clickHouseRepository.queryDqQuarantineReasonSummaryByRecentMinutes(15, 3)).thenReturn(List.of());
        when(clickHouseRepository.queryDqQuarantineExchangeSummary(15, 3)).thenReturn(List.of());
        when(sourceHealthEvidenceService.getSourceHealth(null)).thenReturn(Map.of(
                "globalCoverage", 1.0d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 3,
                "degradedSymbols", 0,
                "activeSymbols", 3,
                "status", "HEALTHY"));

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, stringRedisTemplate, sourceHealthEvidenceService, webSocketPushService,
                scheduledJobCoordinator, evidenceMetrics);
        ReflectionTestUtils.setField(service, "dqIncidentWindowMinutes", 15);
        ReflectionTestUtils.setField(service, "dqIncidentWarningCount", 5L);
        ReflectionTestUtils.setField(service, "dqIncidentAlertCount", 20L);
        ReflectionTestUtils.setField(service, "dqRemediationEnabled", true);
        ReflectionTestUtils.setField(service, "dqRemediationHoldMs", 300_000L);

        boolean executed = service.refresh();

        assertTrue(executed);
        assertEquals("PASS", service.getCurrentSnapshot().status());
        verify(scheduledJobCoordinator).run(eq("dq-incident-monitor"), any(Runnable.class));
        verify(clickHouseRepository).queryDqQuarantineSummaryByRecentMinutes(15);
        verify(sourceHealthEvidenceService).getSourceHealth(null);
    }

    @Test
    void refreshInternalShouldExposeStructuredRefreshResult() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sourceHealthEvidenceService = mock(SourceHealthEvidenceService.class);
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ValueOperations<String, String> stringValueOperations = valueOperations();
        ListOperations<String, String> stringListOperations = listOperations();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        when(stringRedisTemplate.opsForList()).thenReturn(stringListOperations);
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
        when(sourceHealthEvidenceService.getSourceHealth(null)).thenReturn(Map.of(
                "globalCoverage", 0.61d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 6,
                "degradedSymbols", 4,
                "activeSymbols", 10,
                "status", "DEGRADED"));

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, stringRedisTemplate, sourceHealthEvidenceService, webSocketPushService,
                scheduledJobCoordinator, evidenceMetrics);
        ReflectionTestUtils.setField(service, "dqIncidentWindowMinutes", 15);
        ReflectionTestUtils.setField(service, "dqIncidentWarningCount", 5L);
        ReflectionTestUtils.setField(service, "dqIncidentAlertCount", 20L);
        ReflectionTestUtils.setField(service, "dqIncidentBroadcastCooldownMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationEnabled", true);
        ReflectionTestUtils.setField(service, "dqRemediationHoldMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationSymbolLimit", 3);
        ReflectionTestUtils.setField(service, "dqRemediationAuditLimit", 50);

        DqIncidentMonitorService.DqRefreshResult result = service.refreshInternal();

        assertEquals("ALERT", result.rawSnapshot().status());
        assertEquals("ALERT", result.snapshot().status());
        assertEquals("MITIGATING", result.snapshot().lifecycleStatus());
        assertTrue(result.snapshot().operatorActionRequired());
        assertTrue(result.remediationPlan().active());
        assertEquals("PAUSE_EXCHANGE_AND_REDUCE_LOAD", result.remediationPlan().action());
        assertFalse(result.manualOverride().active());
        assertFalse(result.acknowledgement().active());
        assertTrue(result.dqIncidentBroadcasted());
        assertTrue(result.systemMessageBroadcasted());
    }

    @Test
    void applyCurrentStateShouldExposeStructuredCommandResult() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sourceHealthEvidenceService = mock(SourceHealthEvidenceService.class);
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ValueOperations<String, String> stringValueOperations = valueOperations();
        ListOperations<String, String> stringListOperations = listOperations();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        when(stringRedisTemplate.opsForList()).thenReturn(stringListOperations);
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
        when(sourceHealthEvidenceService.getSourceHealth(null)).thenReturn(Map.of(
                "globalCoverage", 0.61d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 6,
                "degradedSymbols", 4,
                "activeSymbols", 10,
                "status", "DEGRADED"));

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, stringRedisTemplate, sourceHealthEvidenceService, webSocketPushService,
                scheduledJobCoordinator, evidenceMetrics);
        ReflectionTestUtils.setField(service, "dqIncidentWindowMinutes", 15);
        ReflectionTestUtils.setField(service, "dqIncidentWarningCount", 5L);
        ReflectionTestUtils.setField(service, "dqIncidentAlertCount", 20L);
        ReflectionTestUtils.setField(service, "dqIncidentBroadcastCooldownMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationEnabled", true);
        ReflectionTestUtils.setField(service, "dqRemediationHoldMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationSymbolLimit", 3);
        ReflectionTestUtils.setField(service, "dqRemediationAuditLimit", 50);

        service.refreshInternal();
        DqIncidentMonitorService.DqCurrentStateResult result = service.applyCurrentState("MANUAL_OVERRIDE_RELEASED");

        assertEquals("MANUAL_OVERRIDE_RELEASED", result.triggerType());
        assertEquals("ALERT", result.previousSnapshot().status());
        assertEquals("ALERT", result.snapshot().status());
        assertEquals("MITIGATING", result.snapshot().lifecycleStatus());
        assertEquals("PAUSE_EXCHANGE_AND_REDUCE_LOAD", result.remediationPlan().action());
        assertFalse(result.manualOverride().active());
        assertFalse(result.acknowledgement().active());
        assertTrue(result.dqIncidentBroadcasted());
        assertTrue(result.systemMessageBroadcasted());
    }

    @Test
    void applyCurrentStateShouldMarkBroadcastFailureWithoutThrowing() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sourceHealthEvidenceService = mock(SourceHealthEvidenceService.class);
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ValueOperations<String, String> stringValueOperations = valueOperations();
        ListOperations<String, String> stringListOperations = listOperations();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        when(stringRedisTemplate.opsForList()).thenReturn(stringListOperations);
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
        when(sourceHealthEvidenceService.getSourceHealth(null)).thenReturn(Map.of(
                "globalCoverage", 0.61d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 6,
                "degradedSymbols", 4,
                "activeSymbols", 10,
                "status", "DEGRADED"));

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, stringRedisTemplate, sourceHealthEvidenceService, webSocketPushService,
                scheduledJobCoordinator, evidenceMetrics);
        ReflectionTestUtils.setField(service, "dqIncidentWindowMinutes", 15);
        ReflectionTestUtils.setField(service, "dqIncidentWarningCount", 5L);
        ReflectionTestUtils.setField(service, "dqIncidentAlertCount", 20L);
        ReflectionTestUtils.setField(service, "dqIncidentBroadcastCooldownMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationEnabled", true);
        ReflectionTestUtils.setField(service, "dqRemediationHoldMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationSymbolLimit", 3);
        ReflectionTestUtils.setField(service, "dqRemediationAuditLimit", 50);

        service.refreshInternal();
        clearInvocations(webSocketPushService);
        doThrow(new IllegalStateException("websocket unavailable"))
                .when(webSocketPushService)
                .pushDqIncident(org.mockito.ArgumentMatchers.<Map<String, Object>>any());
        DqIncidentMonitorService.DqCurrentStateResult result = service.applyCurrentState("MANUAL_OVERRIDE_RELEASED");

        assertEquals("MANUAL_OVERRIDE_RELEASED", result.triggerType());
        assertFalse(result.dqIncidentBroadcasted());
        assertFalse(result.systemMessageBroadcasted());
        assertEquals("ALERT", service.getCurrentSnapshot().status());
        assertEquals("PAUSE_EXCHANGE_AND_REDUCE_LOAD", service.getCurrentRemediationPlan().action());
        verify(webSocketPushService, never()).broadcastSystemMessage(org.mockito.ArgumentMatchers.<Map<String, Object>>any());
    }

    @Test
    void applyCurrentStateShouldMarkCurrentStatePersistenceFailureWithoutBroadcasting() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sourceHealthEvidenceService = mock(SourceHealthEvidenceService.class);
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ValueOperations<String, String> stringValueOperations = valueOperations();
        ListOperations<String, String> stringListOperations = listOperations();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        when(stringRedisTemplate.opsForList()).thenReturn(stringListOperations);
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
        when(sourceHealthEvidenceService.getSourceHealth(null)).thenReturn(Map.of(
                "globalCoverage", 0.61d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 6,
                "degradedSymbols", 4,
                "activeSymbols", 10,
                "status", "DEGRADED"));
        doThrow(new IllegalStateException("redis unavailable"))
                .when(stringValueOperations)
                .set(eq("monitor:dq:incident:current"), anyString(), eq(10L), eq(TimeUnit.MINUTES));

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, stringRedisTemplate, sourceHealthEvidenceService, webSocketPushService,
                scheduledJobCoordinator, evidenceMetrics);
        ReflectionTestUtils.setField(service, "dqIncidentWindowMinutes", 15);
        ReflectionTestUtils.setField(service, "dqIncidentWarningCount", 5L);
        ReflectionTestUtils.setField(service, "dqIncidentAlertCount", 20L);
        ReflectionTestUtils.setField(service, "dqIncidentBroadcastCooldownMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationEnabled", true);
        ReflectionTestUtils.setField(service, "dqRemediationHoldMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationSymbolLimit", 3);
        ReflectionTestUtils.setField(service, "dqRemediationAuditLimit", 50);

        DqIncidentMonitorService.DqCurrentStateResult result = service.applyCurrentState("MANUAL_OVERRIDE_RELEASED");

        assertFalse(result.currentStatePersisted());
        assertTrue(result.remediationAuditRequired());
        assertFalse(result.remediationAuditPersisted());
        assertFalse(result.dqIncidentBroadcasted());
        assertFalse(result.systemMessageBroadcasted());
        assertEquals("STARTING", service.getCurrentSnapshot().status());
        assertFalse(service.getCurrentRemediationPlan().active());
        verify(webSocketPushService, never()).pushDqIncident(org.mockito.ArgumentMatchers.<Map<String, Object>>any());
        verify(webSocketPushService, never()).broadcastSystemMessage(org.mockito.ArgumentMatchers.<Map<String, Object>>any());
        verify(stringListOperations, never()).leftPush(eq("monitor:dq:remediation:audit"), anyString());
        verify(stringListOperations, never()).leftPush(eq("monitor:dq:incident:lifecycle:audit"), anyString());
    }

    @Test
    void refreshInternalShouldSuppressScheduledLifecycleAuditWhenCurrentStatePersistenceFails() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sourceHealthEvidenceService = mock(SourceHealthEvidenceService.class);
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ValueOperations<String, String> stringValueOperations = valueOperations();
        ListOperations<String, String> stringListOperations = listOperations();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        when(stringRedisTemplate.opsForList()).thenReturn(stringListOperations);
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
        when(sourceHealthEvidenceService.getSourceHealth(null)).thenReturn(Map.of(
                "globalCoverage", 0.61d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 6,
                "degradedSymbols", 4,
                "activeSymbols", 10,
                "status", "DEGRADED"));
        doThrow(new IllegalStateException("redis unavailable"))
                .when(stringValueOperations)
                .set(eq("monitor:dq:incident:current"), anyString(), eq(10L), eq(TimeUnit.MINUTES));

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, stringRedisTemplate, sourceHealthEvidenceService, webSocketPushService,
                scheduledJobCoordinator, evidenceMetrics);
        ReflectionTestUtils.setField(service, "dqIncidentWindowMinutes", 15);
        ReflectionTestUtils.setField(service, "dqIncidentWarningCount", 5L);
        ReflectionTestUtils.setField(service, "dqIncidentAlertCount", 20L);
        ReflectionTestUtils.setField(service, "dqIncidentBroadcastCooldownMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationEnabled", true);
        ReflectionTestUtils.setField(service, "dqRemediationHoldMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationSymbolLimit", 3);
        ReflectionTestUtils.setField(service, "dqRemediationAuditLimit", 50);
        ReflectionTestUtils.setField(service, "dqIncidentLifecycleAuditLimit", 50);

        DqIncidentMonitorService.DqRefreshResult result = service.refreshInternal();

        assertFalse(result.currentStatePersisted());
        assertTrue(result.remediationAuditRequired());
        assertFalse(result.remediationAuditPersisted());
        assertFalse(result.dqIncidentBroadcasted());
        assertFalse(result.systemMessageBroadcasted());
        assertEquals("STARTING", service.getCurrentSnapshot().status());
        assertFalse(service.getCurrentRemediationPlan().active());
        verify(stringListOperations, never()).leftPush(eq("monitor:dq:incident:lifecycle:audit"), anyString());
        verify(stringListOperations, never()).leftPush(eq("monitor:dq:remediation:audit"), anyString());
        verify(webSocketPushService, never()).pushDqIncident(org.mockito.ArgumentMatchers.<Map<String, Object>>any());
        verify(webSocketPushService, never()).broadcastSystemMessage(org.mockito.ArgumentMatchers.<Map<String, Object>>any());
    }

    @Test
    void refreshInternalShouldSuppressManualOverrideExpiryAuditWhenCurrentStatePersistenceFails() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sourceHealthEvidenceService = mock(SourceHealthEvidenceService.class);
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ValueOperations<String, String> stringValueOperations = valueOperations();
        ListOperations<String, String> stringListOperations = listOperations();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        when(stringRedisTemplate.opsForList()).thenReturn(stringListOperations);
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
        when(sourceHealthEvidenceService.getSourceHealth(null)).thenReturn(Map.of(
                "globalCoverage", 0.74d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 9,
                "degradedSymbols", 1,
                "activeSymbols", 10,
                "status", "DEGRADED"));

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, stringRedisTemplate, sourceHealthEvidenceService, webSocketPushService,
                scheduledJobCoordinator, evidenceMetrics);
        ReflectionTestUtils.setField(service, "dqIncidentWindowMinutes", 15);
        ReflectionTestUtils.setField(service, "dqIncidentWarningCount", 5L);
        ReflectionTestUtils.setField(service, "dqIncidentAlertCount", 20L);
        ReflectionTestUtils.setField(service, "dqRemediationEnabled", true);
        ReflectionTestUtils.setField(service, "dqRemediationHoldMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationSymbolLimit", 3);
        ReflectionTestUtils.setField(service, "dqRemediationAuditLimit", 50);
        ReflectionTestUtils.setField(service, "dqManualOverrideAuditLimit", 50);
        ReflectionTestUtils.setField(service, "dqManualOverrideMaxHoldMs", 21_600_000L);

        service.refreshInternal();
        DqIncidentMonitorService.DqManualOverrideSnapshot override = service.applyManualOverride(
                new DqIncidentMonitorService.DqManualOverrideCommand(
                        "ops-amy",
                        "manual containment",
                        "INC-42",
                        "OKX",
                        List.of("BTC-USDT"),
                        false,
                        true,
                        300_000L));
        clearInvocations(stringListOperations, webSocketPushService);
        when(stringValueOperations.get("control:collector:dq:remediation:manual")).thenReturn(expiredManualState(override));
        doThrow(new IllegalStateException("redis unavailable"))
                .when(stringValueOperations)
                .set(eq("monitor:dq:incident:current"), anyString(), eq(10L), eq(TimeUnit.MINUTES));

        DqIncidentMonitorService.DqRefreshResult result = service.refreshInternal();

        assertFalse(result.currentStatePersisted());
        assertTrue(result.remediationAuditRequired());
        assertFalse(result.remediationAuditPersisted());
        assertFalse(result.dqIncidentBroadcasted());
        assertFalse(result.systemMessageBroadcasted());
        verify(stringListOperations, never()).leftPush(eq("monitor:dq:remediation:manual:audit"), anyString());
        verify(stringListOperations, never()).leftPush(eq("monitor:dq:remediation:audit"), anyString());
        verify(webSocketPushService, never()).pushDqIncident(org.mockito.ArgumentMatchers.<Map<String, Object>>any());
        verify(webSocketPushService, never()).broadcastSystemMessage(org.mockito.ArgumentMatchers.<Map<String, Object>>any());
    }

    @Test
    void refreshInternalShouldExposeScheduledLifecycleAuditFailure() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sourceHealthEvidenceService = mock(SourceHealthEvidenceService.class);
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ValueOperations<String, String> stringValueOperations = valueOperations();
        ListOperations<String, String> stringListOperations = listOperations();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        when(stringRedisTemplate.opsForList()).thenReturn(stringListOperations);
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
        when(sourceHealthEvidenceService.getSourceHealth(null)).thenReturn(Map.of(
                "globalCoverage", 0.61d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 6,
                "degradedSymbols", 4,
                "activeSymbols", 10,
                "status", "DEGRADED"));
        doThrow(new IllegalStateException("redis unavailable"))
                .when(stringListOperations)
                .leftPush(eq("monitor:dq:incident:lifecycle:audit"), anyString());

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, stringRedisTemplate, sourceHealthEvidenceService, webSocketPushService,
                scheduledJobCoordinator, evidenceMetrics);
        ReflectionTestUtils.setField(service, "dqIncidentWindowMinutes", 15);
        ReflectionTestUtils.setField(service, "dqIncidentWarningCount", 5L);
        ReflectionTestUtils.setField(service, "dqIncidentAlertCount", 20L);
        ReflectionTestUtils.setField(service, "dqIncidentBroadcastCooldownMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationEnabled", true);
        ReflectionTestUtils.setField(service, "dqRemediationHoldMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationSymbolLimit", 3);
        ReflectionTestUtils.setField(service, "dqRemediationAuditLimit", 50);
        ReflectionTestUtils.setField(service, "dqIncidentLifecycleAuditLimit", 50);

        DqIncidentMonitorService.DqRefreshResult result = service.refreshInternal();

        assertTrue(result.currentStatePersisted());
        assertTrue(result.remediationAuditRequired());
        assertTrue(result.remediationAuditPersisted());
        assertTrue(result.lifecycleAuditRequired());
        assertFalse(result.lifecycleAuditPersisted());
        assertFalse(result.manualOverrideExpiryAuditRequired());
        assertFalse(result.manualOverrideExpiryAuditPersisted());
        assertTrue(result.dqIncidentBroadcasted());
        assertTrue(result.systemMessageBroadcasted());
    }

    @Test
    void refreshInternalShouldExposeManualOverrideExpiryAuditFailure() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sourceHealthEvidenceService = mock(SourceHealthEvidenceService.class);
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ValueOperations<String, String> stringValueOperations = valueOperations();
        ListOperations<String, String> stringListOperations = listOperations();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        when(stringRedisTemplate.opsForList()).thenReturn(stringListOperations);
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
        when(sourceHealthEvidenceService.getSourceHealth(null)).thenReturn(Map.of(
                "globalCoverage", 0.74d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 9,
                "degradedSymbols", 1,
                "activeSymbols", 10,
                "status", "DEGRADED"));

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, stringRedisTemplate, sourceHealthEvidenceService, webSocketPushService,
                scheduledJobCoordinator, evidenceMetrics);
        ReflectionTestUtils.setField(service, "dqIncidentWindowMinutes", 15);
        ReflectionTestUtils.setField(service, "dqIncidentWarningCount", 5L);
        ReflectionTestUtils.setField(service, "dqIncidentAlertCount", 20L);
        ReflectionTestUtils.setField(service, "dqRemediationEnabled", true);
        ReflectionTestUtils.setField(service, "dqRemediationHoldMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationSymbolLimit", 3);
        ReflectionTestUtils.setField(service, "dqRemediationAuditLimit", 50);
        ReflectionTestUtils.setField(service, "dqManualOverrideAuditLimit", 50);
        ReflectionTestUtils.setField(service, "dqManualOverrideMaxHoldMs", 21_600_000L);

        service.refreshInternal();
        DqIncidentMonitorService.DqManualOverrideSnapshot override = service.applyManualOverride(
                new DqIncidentMonitorService.DqManualOverrideCommand(
                        "ops-amy",
                        "manual containment",
                        "INC-42",
                        "OKX",
                        List.of("BTC-USDT"),
                        false,
                        true,
                        300_000L));
        clearInvocations((Object) stringListOperations);
        when(stringValueOperations.get("control:collector:dq:remediation:manual")).thenReturn(expiredManualState(override));
        doThrow(new IllegalStateException("redis unavailable"))
                .when(stringListOperations)
                .leftPush(eq("monitor:dq:remediation:manual:audit"), anyString());

        DqIncidentMonitorService.DqRefreshResult result = service.refreshInternal();

        assertTrue(result.currentStatePersisted());
        assertTrue(result.remediationAuditRequired());
        assertTrue(result.remediationAuditPersisted());
        assertTrue(result.lifecycleAuditRequired());
        assertTrue(result.lifecycleAuditPersisted());
        assertTrue(result.manualOverrideExpiryAuditRequired());
        assertFalse(result.manualOverrideExpiryAuditPersisted());
    }

    @Test
    void applyCurrentStateShouldMarkRemediationAuditFailureWithoutBlockingBroadcast() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sourceHealthEvidenceService = mock(SourceHealthEvidenceService.class);
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ValueOperations<String, String> stringValueOperations = valueOperations();
        ListOperations<String, String> stringListOperations = listOperations();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        when(stringRedisTemplate.opsForList()).thenReturn(stringListOperations);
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
        when(sourceHealthEvidenceService.getSourceHealth(null)).thenReturn(Map.of(
                "globalCoverage", 0.61d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 6,
                "degradedSymbols", 4,
                "activeSymbols", 10,
                "status", "DEGRADED"));
        doThrow(new IllegalStateException("redis unavailable"))
                .when(stringListOperations)
                .leftPush(eq("monitor:dq:remediation:audit"), anyString());

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, stringRedisTemplate, sourceHealthEvidenceService, webSocketPushService,
                scheduledJobCoordinator, evidenceMetrics);
        ReflectionTestUtils.setField(service, "dqIncidentWindowMinutes", 15);
        ReflectionTestUtils.setField(service, "dqIncidentWarningCount", 5L);
        ReflectionTestUtils.setField(service, "dqIncidentAlertCount", 20L);
        ReflectionTestUtils.setField(service, "dqIncidentBroadcastCooldownMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationEnabled", true);
        ReflectionTestUtils.setField(service, "dqRemediationHoldMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationSymbolLimit", 3);
        ReflectionTestUtils.setField(service, "dqRemediationAuditLimit", 50);

        DqIncidentMonitorService.DqCurrentStateResult result = service.applyCurrentState("MANUAL_OVERRIDE_RELEASED");

        assertTrue(result.currentStatePersisted());
        assertTrue(result.remediationAuditRequired());
        assertFalse(result.remediationAuditPersisted());
        assertTrue(result.dqIncidentBroadcasted());
        assertTrue(result.systemMessageBroadcasted());
        verify(webSocketPushService).pushDqIncident(org.mockito.ArgumentMatchers.<Map<String, Object>>any());
        verify(webSocketPushService).broadcastSystemMessage(org.mockito.ArgumentMatchers.<Map<String, Object>>any());
    }

    @Test
    void evaluateCurrentIncidentShouldStayPassWhenQuarantineIsStable() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sourceHealthEvidenceService = mock(SourceHealthEvidenceService.class);
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ValueOperations<String, String> stringValueOperations = valueOperations();
        ListOperations<String, String> stringListOperations = listOperations();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        when(stringRedisTemplate.opsForList()).thenReturn(stringListOperations);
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
        when(sourceHealthEvidenceService.getSourceHealth(null)).thenReturn(Map.of(
                "globalCoverage", 0.95d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 10,
                "degradedSymbols", 0,
                "activeSymbols", 10,
                "status", "HEALTHY"));

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, stringRedisTemplate, sourceHealthEvidenceService, webSocketPushService,
                scheduledJobCoordinator, evidenceMetrics);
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
    @Test
    void refreshShouldBroadcastWhenQuarantineBurstAndSourceDegraded() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sourceHealthEvidenceService = mock(SourceHealthEvidenceService.class);
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ValueOperations<String, String> stringValueOperations = valueOperations();
        ListOperations<String, String> stringListOperations = listOperations();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        when(stringRedisTemplate.opsForList()).thenReturn(stringListOperations);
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
        when(sourceHealthEvidenceService.getSourceHealth(null)).thenReturn(Map.of(
                "globalCoverage", 0.61d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 6,
                "degradedSymbols", 4,
                "activeSymbols", 10,
                "status", "DEGRADED"));

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, stringRedisTemplate, sourceHealthEvidenceService, webSocketPushService,
                scheduledJobCoordinator, evidenceMetrics);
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
        assertTrue(remediationPlan.control().pauses("BYBIT"));
        assertEquals("", remediationPlan.exchange());
        assertTrue(remediationPlan.pauseExchange());
        assertEquals("MULTIPLE", remediationPlan.scope());
        assertEquals(List.of("BTC-USDT", "ETH-USDT", "SOL-USDT"), remediationPlan.suppressedSymbols());
        verify(stringValueOperations).set(eq("monitor:dq:incident:current"), org.mockito.ArgumentMatchers.isA(String.class), eq(10L), eq(java.util.concurrent.TimeUnit.MINUTES));
        verify(stringRedisTemplate).execute(org.mockito.ArgumentMatchers.<RedisCallback<Boolean>>any());
        assertEquals(300_000L, remediationPlan.expireAt() - remediationPlan.updatedAt());
        verify(stringListOperations).leftPush(eq("monitor:dq:remediation:audit"), org.mockito.ArgumentMatchers.anyString());
        verify(stringListOperations).leftPush(eq("monitor:dq:incident:lifecycle:audit"), org.mockito.ArgumentMatchers.anyString());
        verify(stringListOperations).trim("monitor:dq:remediation:audit", 0, 49);
        verify(stringListOperations).trim("monitor:dq:incident:lifecycle:audit", 0, 49);
        verify(webSocketPushService).pushDqIncident(org.mockito.ArgumentMatchers.<Map<String, Object>>argThat(payload ->
                "DQ_INCIDENT".equals(payload.get("type"))
                        && "SCHEDULED_REFRESH".equals(payload.get("triggerType"))
                        && payload.get("remediation") instanceof Map<?, ?>
                        && payload.get("manualOverride") instanceof Map<?, ?>
                        && payload.get("acknowledgement") instanceof Map<?, ?>));
        verify(webSocketPushService).broadcastSystemMessage(org.mockito.ArgumentMatchers.<Map<String, Object>>any());
    }
    @Test
    void refreshShouldNotBroadcastRepeatedPassSnapshot() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sourceHealthEvidenceService = mock(SourceHealthEvidenceService.class);
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ValueOperations<String, String> stringValueOperations = valueOperations();
        ListOperations<String, String> stringListOperations = listOperations();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        when(stringRedisTemplate.opsForList()).thenReturn(stringListOperations);
        when(clickHouseRepository.queryDqQuarantineSummaryByRecentMinutes(15)).thenReturn(Map.of(
                "recent_quarantined", 0L,
                "affected_symbols", 0L,
                "affected_sources", 0L));
        when(clickHouseRepository.queryDqQuarantineReasonSummaryByRecentMinutes(15, 3)).thenReturn(List.of());
        when(clickHouseRepository.queryDqQuarantineExchangeSummary(15, 3)).thenReturn(List.of());
        when(sourceHealthEvidenceService.getSourceHealth(null)).thenReturn(Map.of(
                "globalCoverage", 0.98d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 10,
                "degradedSymbols", 0,
                "activeSymbols", 10,
                "status", "HEALTHY"));

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, stringRedisTemplate, sourceHealthEvidenceService, webSocketPushService,
                scheduledJobCoordinator, evidenceMetrics);
        ReflectionTestUtils.setField(service, "dqIncidentWindowMinutes", 15);
        ReflectionTestUtils.setField(service, "dqIncidentWarningCount", 5L);
        ReflectionTestUtils.setField(service, "dqIncidentAlertCount", 20L);
        ReflectionTestUtils.setField(service, "dqRemediationEnabled", true);
        ReflectionTestUtils.setField(service, "dqRemediationHoldMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationSymbolLimit", 3);
        ReflectionTestUtils.setField(service, "dqRemediationAuditLimit", 50);

        service.refreshInternal();
        service.refreshInternal();

        verify(webSocketPushService, never()).broadcastSystemMessage(org.mockito.ArgumentMatchers.<Map<String, Object>>any());
    }
    @Test
    void buildRemediationPlanShouldSuppressLowDqScoreBeforeBurstThreshold() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sourceHealthEvidenceService = mock(SourceHealthEvidenceService.class);
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ValueOperations<String, String> stringValueOperations = valueOperations();
        ListOperations<String, String> stringListOperations = listOperations();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        when(stringRedisTemplate.opsForList()).thenReturn(stringListOperations);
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
        when(sourceHealthEvidenceService.getSourceHealth(null)).thenReturn(Map.of(
                "globalCoverage", 0.96d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 10,
                "degradedSymbols", 0,
                "activeSymbols", 10,
                "status", "HEALTHY"));

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, stringRedisTemplate, sourceHealthEvidenceService, webSocketPushService,
                scheduledJobCoordinator, evidenceMetrics);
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
        Map<String, Object> gapReport = DqIncidentGapReportPayloads.gapReport(snapshot, plan, System.currentTimeMillis());

        assertEquals("WATCH", snapshot.status());
        assertTrue(snapshot.escalated());
        assertEquals("MITIGATING", snapshot.lifecycleStatus());
        assertTrue(plan.active());
        assertEquals("SUPPRESS_SYMBOLS", plan.action());
        assertEquals(List.of("BTC-USDT"), plan.suppressedSymbols());
        assertTrue(plan.reason().contains("lowDqScore=0.08"));
        assertEquals(true, gapReport.get("replayRecommended"));
    }

    @Test
    void buildRemediationPlanShouldSkipSymbolSummaryWhenIncidentHasNoPressure() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sourceHealthEvidenceService = mock(SourceHealthEvidenceService.class);
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(clickHouseRepository.queryDqQuarantineSymbolSummaryByRecentMinutes(15, "OKX", 3)).thenReturn(List.of(
                Map.of("std_symbol", "BTC-USDT", "rejected_count", 1L)));

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, stringRedisTemplate, sourceHealthEvidenceService, webSocketPushService,
                scheduledJobCoordinator, evidenceMetrics);
        ReflectionTestUtils.setField(service, "dqRemediationEnabled", true);
        ReflectionTestUtils.setField(service, "dqRemediationHoldMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationSymbolLimit", 3);
        ReflectionTestUtils.setField(service, "dqRemediationScoreSuppressionThreshold", 0.35d);

        DqIncidentMonitorService.DqRemediationPlan plan = service.buildRemediationPlan(
                new DqIncidentMonitorService.DqIncidentSnapshot(
                        "PASS",
                        false,
                        "INFO",
                        "stable",
                        15,
                        5L,
                        20L,
                        1L,
                        1L,
                        1L,
                        null,
                        0.88d,
                        0.72d,
                        "HEALTHY",
                        0.98d,
                        0.80d,
                        10,
                        0,
                        10,
                        "MINOR",
                        1L,
                        "OKX",
                        1L,
                        List.of(Map.of("reason_code", "MINOR", "rejected_count", 1L)),
                        List.of(Map.of("exchange", "OKX", "rejected_count", 1L)),
                        List.of("stable"),
                        10_000L));

        assertFalse(plan.active());
        assertEquals("stable", plan.reason());
        assertEquals(List.of(), plan.impactedSymbols());
        verify(clickHouseRepository, never()).queryDqQuarantineSymbolSummaryByRecentMinutes(15, "OKX", 3);
    }

    @Test
    void refreshInternalShouldDegradeWhenSymbolSummaryQueryFails() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sourceHealthEvidenceService = mock(SourceHealthEvidenceService.class);
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ValueOperations<String, String> stringValueOperations = valueOperations();
        ListOperations<String, String> stringListOperations = listOperations();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        when(stringRedisTemplate.opsForList()).thenReturn(stringListOperations);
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
        when(clickHouseRepository.queryDqQuarantineSymbolSummaryByRecentMinutes(15, "BYBIT", 3))
                .thenThrow(new IllegalStateException("clickhouse unavailable"));
        when(sourceHealthEvidenceService.getSourceHealth(null)).thenReturn(Map.of(
                "globalCoverage", 0.61d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 6,
                "degradedSymbols", 4,
                "activeSymbols", 10,
                "status", "DEGRADED"));

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, stringRedisTemplate, sourceHealthEvidenceService, webSocketPushService,
                scheduledJobCoordinator, evidenceMetrics);
        ReflectionTestUtils.setField(service, "dqIncidentWindowMinutes", 15);
        ReflectionTestUtils.setField(service, "dqIncidentWarningCount", 5L);
        ReflectionTestUtils.setField(service, "dqIncidentAlertCount", 20L);
        ReflectionTestUtils.setField(service, "dqIncidentBroadcastCooldownMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationEnabled", true);
        ReflectionTestUtils.setField(service, "dqRemediationHoldMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationSymbolLimit", 3);
        ReflectionTestUtils.setField(service, "dqRemediationScoreSuppressionThreshold", 0.35d);

        DqIncidentMonitorService.DqRefreshResult result = service.refreshInternal();

        assertEquals("ALERT", result.snapshot().status());
        assertTrue(result.currentStatePersisted());
        assertTrue(result.remediationPlan().active());
        assertEquals("REDUCE_LOAD", result.remediationPlan().action());
        assertTrue(result.remediationPlan().forceLoadShedding());
        assertFalse(result.remediationPlan().pauseExchange());
        assertEquals(List.of(), result.remediationPlan().suppressedSymbols());
        assertEquals(List.of(), result.remediationPlan().impactedSymbols());
        assertEquals(DqRemediationEvidence.Targets.UNAVAILABLE, result.remediationPlan().evidence().targets());
        assertTrue(result.remediationPlan().evidence().pending());
        assertEvidenceReadFailures(0, 0, 1);
    }

    @Test
    void invalidQuarantineAggregatesPreserveLiveControlsUntilMeasuredZero() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(contains("recent_quarantined"), anyString()))
                .thenReturn(List.of(Map.of("recent_quarantined", " 20 ", "affected_symbols", 1L, "affected_sources", 1L)))
                .thenReturn(List.of())
                .thenReturn(List.of(Map.of("recent_quarantined", 0L, "affected_symbols", 0L, "affected_sources", "unknown")))
                .thenReturn(List.of(Map.of("recent_quarantined", 0L, "affected_symbols", 0L, "affected_sources", 0L)));
        when(jdbc.queryForList(contains("GROUP BY exchange"), anyString(), eq(3)))
                .thenReturn(List.of(Map.of("exchange", "OKX", "rejected_count", 20L)))
                .thenReturn(List.of());
        when(jdbc.queryForList(contains("GROUP BY std_symbol"), anyString(), eq("OKX"), eq(3)))
                .thenReturn(List.of(Map.of("std_symbol", "BTC-USDT", "rejected_count", 20L)));
        var redis = RedisStringCommandStub.create();
        when(redis.template().opsForList()).thenReturn(listOperations());
        var sources = mock(SourceHealthEvidenceService.class);
        when(sources.getSourceHealth(null)).thenReturn(Map.of(
                "available", true, "globalCoverage", 1.0d, "minHealthyCoverage", 0.8d,
                "activeSymbols", 1, "healthySymbols", 1, "degradedSymbols", 0));
        var service = new DqIncidentMonitorService(new ClickHouseRepository(jdbc, mock(ClickHouseMonitoringTrends.class)),
                redis.template(), sources,
                mock(WebSocketPushService.class), mock(ScheduledJobCoordinator.class), evidenceMetrics);

        var alert = service.refreshInternal();
        assertTrue(alert.currentStatePersisted());
        assertEquals("ALERT", alert.snapshot().status());
        assertEquals(20L, alert.snapshot().recentQuarantinedEvents());
        var original = alert.remediationPlan();
        assertTrue(original.forceLoadShedding());
        assertEquals(List.of("BTC-USDT"), original.suppressedSymbols());

        for (int attempt = 0; attempt < 2; attempt++) {
            var unknown = service.refreshInternal();
            assertTrue(unknown.currentStatePersisted());
            assertEquals("UNKNOWN", unknown.snapshot().status());
            assertEquals("EVIDENCE_UNAVAILABLE", unknown.snapshot().topReasonCode());
            assertEquals("MITIGATING", unknown.snapshot().lifecycleStatus());
            var held = service.getCurrentRemediationPlan();
            assertEquals(DqRemediationEvidence.Pressure.UNKNOWN, held.evidence().pressure());
            assertEquals(original.measures(), held.measures());
            assertEquals(original.expireAt(), held.expireAt());
        }

        var measuredZero = service.refreshInternal();
        assertTrue(measuredZero.currentStatePersisted());
        assertEquals("PASS", measuredZero.snapshot().status());
        assertEquals(0L, measuredZero.snapshot().recentQuarantinedEvents());
        var released = service.getCurrentRemediationPlan();
        assertEquals(DqRemediationEvidence.Pressure.INACTIVE, released.evidence().pressure());
        assertTrue(released.measures().isEmpty());
        assertEvidenceReadFailures(2, 0, 0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"summary", "reasons", "exchanges"})
    void refreshInternalShouldDegradeToUnknownWhenPrimaryEvidenceQueryFails(String read) {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sourceHealthEvidenceService = mock(SourceHealthEvidenceService.class);
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ValueOperations<String, String> stringValueOperations = valueOperations();
        ListOperations<String, String> stringListOperations = listOperations();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        when(stringRedisTemplate.opsForList()).thenReturn(stringListOperations);
        var storageFailure = new IllegalStateException(SENSITIVE_FAILURE);
        switch (read) {
            case "summary" -> when(clickHouseRepository.queryDqQuarantineSummaryByRecentMinutes(15))
                    .thenThrow(storageFailure);
            case "reasons" -> when(clickHouseRepository.queryDqQuarantineReasonSummaryByRecentMinutes(15, 3))
                    .thenThrow(storageFailure);
            case "exchanges" -> when(clickHouseRepository.queryDqQuarantineExchangeSummary(15, 3))
                    .thenThrow(storageFailure);
            default -> throw new IllegalArgumentException(read);
        }

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, stringRedisTemplate, sourceHealthEvidenceService, webSocketPushService,
                scheduledJobCoordinator, evidenceMetrics);
        ReflectionTestUtils.setField(service, "dqIncidentWindowMinutes", 15);
        ReflectionTestUtils.setField(service, "dqIncidentWarningCount", 5L);
        ReflectionTestUtils.setField(service, "dqIncidentAlertCount", 20L);
        ReflectionTestUtils.setField(service, "dqIncidentBroadcastCooldownMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationEnabled", true);
        ReflectionTestUtils.setField(service, "dqRemediationHoldMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationSymbolLimit", 3);

        DqIncidentMonitorService.DqRefreshResult[] resultHolder = new DqIncidentMonitorService.DqRefreshResult[1];
        String logs = captureLogs(() -> resultHolder[0] = service.refreshInternal());
        DqIncidentMonitorService.DqRefreshResult result = resultHolder[0];

        assertEquals("UNKNOWN", result.snapshot().status());
        assertFalse(result.snapshot().escalated());
        assertEquals("MEDIUM", result.snapshot().severity());
        assertEquals("EVIDENCE_UNAVAILABLE", result.snapshot().topReasonCode());
        assertTrue(result.snapshot().statusReason().contains("primaryEvidence=unavailable"));
        assertTrue(result.snapshot().statusReason().contains("errorType=IllegalStateException"));
        assertFalse(result.snapshot().statusReason().contains("must-not-log"));
        assertFalse(logs.contains("must-not-log"));
        assertTrue(logs.contains("IllegalStateException"));
        assertTrue(result.currentStatePersisted());
        assertFalse(result.remediationPlan().active());
        assertEquals("NONE", result.remediationPlan().action());
        assertTrue(result.remediationPlan().reason().contains("primaryEvidence=unavailable"));
        assertFalse(result.dqIncidentBroadcasted());
        assertFalse(result.systemMessageBroadcasted());
        verify(clickHouseRepository).queryDqQuarantineSummaryByRecentMinutes(15);
        verifyNoInteractions(sourceHealthEvidenceService, webSocketPushService);
        assertEvidenceReadFailures(1, 0, 0);
    }

    private void assertEvidenceReadFailures(double primary, double source, double impactedTargets) {
        String counter = "crypto_dq_incident_evidence_read_failures_total";
        assertEquals(Set.of(
                counter + "{stage=\"primary\"} " + primary,
                counter + "{stage=\"source\"} " + source,
                counter + "{stage=\"impacted_targets\"} " + impactedTargets),
                evidenceMetrics.scrape().lines()
                        .filter(line -> line.startsWith(counter + "{"))
                        .collect(Collectors.toSet()));
    }

    @Test
    void manualOverrideShouldTakePrecedenceOverAutoPlan() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sourceHealthEvidenceService = mock(SourceHealthEvidenceService.class);
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ValueOperations<String, String> stringValueOperations = valueOperations();
        ListOperations<String, String> stringListOperations = listOperations();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        when(stringRedisTemplate.opsForList()).thenReturn(stringListOperations);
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
        when(sourceHealthEvidenceService.getSourceHealth(null)).thenReturn(Map.of(
                "globalCoverage", 0.74d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 9,
                "degradedSymbols", 1,
                "activeSymbols", 10,
                "status", "DEGRADED"));

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, stringRedisTemplate, sourceHealthEvidenceService, webSocketPushService,
                scheduledJobCoordinator, evidenceMetrics);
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
                        false,
                        true,
                        300_000L));

        assertTrue(override.active());
        assertEquals("OKX", override.exchange());
        assertEquals("ops-amy", override.operator());
        DqIncidentMonitorService.DqRemediationPlan remediationPlan = service.getCurrentRemediationPlan();
        assertTrue(remediationPlan.active());
        assertEquals("PAUSE_EXCHANGE_AND_REDUCE_LOAD", remediationPlan.action());
        assertTrue(remediationPlan.reason().contains("manualOverride"));
        verify(webSocketPushService).pushDqIncident(org.mockito.ArgumentMatchers.argThat(payload ->
                payload instanceof Map<?, ?> push && "MANUAL_OVERRIDE_APPLIED".equals(push.get("triggerType"))
                        && !payload.toString().contains("ops-amy")
                        && !payload.toString().contains("INC-42")
                        && !payload.toString().contains("manual containment")));
        verify(stringValueOperations).set(eq("control:collector:dq:remediation:manual"), org.mockito.ArgumentMatchers.isA(String.class), anyLong(), eq(java.util.concurrent.TimeUnit.MILLISECONDS));
        verify(stringListOperations).leftPush(eq("monitor:dq:remediation:manual:audit"), org.mockito.ArgumentMatchers.anyString());
        verify(stringListOperations).leftPush(eq("monitor:dq:remediation:audit"), org.mockito.ArgumentMatchers.argThat(auditJsonMatches(payload ->
                "MANUAL_OVERRIDE_APPLIED".equals(payload.get("triggerType"))
                        && "UPDATED".equals(payload.get("changeType"))
                        && "REDUCE_LOAD_AND_SUPPRESS_SYMBOLS".equals(payload.get("previousAction"))
                        && "PAUSE_EXCHANGE_AND_REDUCE_LOAD".equals(payload.get("action"))
                        && "".equals(payload.get("previousExchange"))
                        && payload.get("previousMeasures") instanceof List<?> measures
                        && measures.stream().anyMatch(value -> value instanceof Map<?, ?> measure && "OKX".equals(measure.get("exchange")))
                        && List.of("BTC-USDT").equals(payload.get("previousSuppressedSymbols")))));
    }

    @Test
    void expiredManualOverrideShouldAuditAutomaticRecoveryContext() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sourceHealthEvidenceService = mock(SourceHealthEvidenceService.class);
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ValueOperations<String, String> stringValueOperations = valueOperations();
        ListOperations<String, String> stringListOperations = listOperations();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        when(stringRedisTemplate.opsForList()).thenReturn(stringListOperations);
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
        when(sourceHealthEvidenceService.getSourceHealth(null)).thenReturn(Map.of(
                "globalCoverage", 0.74d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 9,
                "degradedSymbols", 1,
                "activeSymbols", 10,
                "status", "DEGRADED"));

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, stringRedisTemplate, sourceHealthEvidenceService, webSocketPushService,
                scheduledJobCoordinator, evidenceMetrics);
        ReflectionTestUtils.setField(service, "dqIncidentWindowMinutes", 15);
        ReflectionTestUtils.setField(service, "dqIncidentWarningCount", 5L);
        ReflectionTestUtils.setField(service, "dqIncidentAlertCount", 20L);
        ReflectionTestUtils.setField(service, "dqRemediationEnabled", true);
        ReflectionTestUtils.setField(service, "dqRemediationHoldMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationSymbolLimit", 3);
        ReflectionTestUtils.setField(service, "dqRemediationAuditLimit", 50);
        ReflectionTestUtils.setField(service, "dqManualOverrideAuditLimit", 50);
        ReflectionTestUtils.setField(service, "dqManualOverrideMaxHoldMs", 21_600_000L);

        service.refreshInternal();
        DqIncidentMonitorService.DqManualOverrideSnapshot override = service.applyManualOverride(
                new DqIncidentMonitorService.DqManualOverrideCommand(
                        "ops-amy",
                        "manual containment",
                        "INC-42",
                        "OKX",
                        List.of("BTC-USDT"),
                        false,
                        true,
                        300_000L));
        when(stringValueOperations.get("control:collector:dq:remediation:manual")).thenReturn(expiredManualState(override));

        service.refreshInternal();

        DqIncidentMonitorService.DqRemediationPlan remediationPlan = service.getCurrentRemediationPlan();
        assertEquals("REDUCE_LOAD_AND_SUPPRESS_SYMBOLS", remediationPlan.action());
        verify(stringListOperations).leftPush(eq("monitor:dq:remediation:audit"), org.mockito.ArgumentMatchers.argThat(auditJsonMatches(payload ->
                "SCHEDULED_REFRESH".equals(payload.get("triggerType"))
                        && Boolean.TRUE.equals(payload.get("manualOverrideExpired"))
                        && "ops-amy".equals(payload.get("manualOverrideOperator"))
                        && "INC-42".equals(payload.get("manualOverrideTicketId"))
                        && "UPDATED".equals(payload.get("changeType"))
                        && "PAUSE_EXCHANGE_AND_REDUCE_LOAD".equals(payload.get("previousAction"))
                        && "REDUCE_LOAD_AND_SUPPRESS_SYMBOLS".equals(payload.get("action"))
                        && "".equals(payload.get("previousExchange"))
                        && payload.get("previousMeasures") instanceof List<?> measures
                        && measures.stream().anyMatch(value -> value instanceof Map<?, ?> measure && "OKX".equals(measure.get("exchange")))
                        && "".equals(payload.get("exchange"))
                        && List.of("BTC-USDT").equals(payload.get("previousSuppressedSymbols")))));
        verify(stringListOperations).leftPush(eq("monitor:dq:remediation:manual:audit"), org.mockito.ArgumentMatchers.argThat(auditJsonMatches(payload ->
                "MANUAL_EXPIRED".equals(payload.get("changeType"))
                        && Boolean.FALSE.equals(payload.get("active"))
                        && "ops-amy".equals(payload.get("operator"))
                        && "INC-42".equals(payload.get("ticketId"))
                        && "PAUSE_EXCHANGE_AND_REDUCE_LOAD".equals(payload.get("action"))
                        && "OKX".equals(payload.get("exchange"))
                        && List.of("BTC-USDT").equals(payload.get("suppressedSymbols")))));
    }

    @Test
    void acknowledgeIncidentShouldPersistAcknowledgementAudit() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sourceHealthEvidenceService = mock(SourceHealthEvidenceService.class);
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ValueOperations<String, String> stringValueOperations = valueOperations();
        ListOperations<String, String> stringListOperations = listOperations();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        when(stringRedisTemplate.opsForList()).thenReturn(stringListOperations);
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
        when(sourceHealthEvidenceService.getSourceHealth(null)).thenReturn(Map.of(
                "globalCoverage", 0.61d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 6,
                "degradedSymbols", 4,
                "activeSymbols", 10,
                "status", "DEGRADED"));

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, stringRedisTemplate, sourceHealthEvidenceService, webSocketPushService,
                scheduledJobCoordinator, evidenceMetrics);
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
        verify(stringValueOperations).set(eq("monitor:dq:incident:ack:current"), org.mockito.ArgumentMatchers.isA(String.class),
                longThat(ttl -> ttl > 0L && ttl <= 600000L), eq(java.util.concurrent.TimeUnit.MILLISECONDS));
        verify(stringListOperations).leftPush(eq("monitor:dq:incident:ack:audit"), org.mockito.ArgumentMatchers.anyString());
        verify(stringListOperations).leftPush(eq("monitor:dq:incident:lifecycle:audit"), org.mockito.ArgumentMatchers.argThat(auditJsonMatches(payload ->
                "INCIDENT_ACKNOWLEDGED".equals(payload.get("triggerType"))
                        && Boolean.FALSE.equals(payload.get("operatorActionRequired"))
                        && String.valueOf(payload.get("reason")).contains("acknowledged"))));
    }

    @Test
    void acknowledgeIncidentWithResultShouldExposeAckAuditFailureWithoutBlockingCurrentState() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sourceHealthEvidenceService = mock(SourceHealthEvidenceService.class);
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ValueOperations<String, String> stringValueOperations = valueOperations();
        ListOperations<String, String> stringListOperations = listOperations();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        when(stringRedisTemplate.opsForList()).thenReturn(stringListOperations);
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
        when(sourceHealthEvidenceService.getSourceHealth(null)).thenReturn(Map.of(
                "globalCoverage", 0.61d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 6,
                "degradedSymbols", 4,
                "activeSymbols", 10,
                "status", "DEGRADED"));

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, stringRedisTemplate, sourceHealthEvidenceService, webSocketPushService,
                scheduledJobCoordinator, evidenceMetrics);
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
        clearInvocations(stringValueOperations, stringListOperations, webSocketPushService);
        doThrow(new IllegalStateException("redis unavailable"))
                .when(stringListOperations)
                .leftPush(eq("monitor:dq:incident:ack:audit"), anyString());

        DqIncidentMonitorService.DqIncidentAcknowledgementCommandResult result = service.acknowledgeIncidentWithResult(
                new DqIncidentMonitorService.DqIncidentAckCommand(
                        "ops-bob",
                        "triaged and tracking source fallback",
                        "INC-43",
                        600_000L));

        assertTrue(result.acknowledgement().active());
        assertEquals("ops-bob", result.acknowledgement().operator());
        assertEquals("ALERT", result.acknowledgement().incidentStatus());
        assertTrue(result.acknowledgementPersisted());
        assertTrue(result.acknowledgementAuditRequired());
        assertFalse(result.acknowledgementAuditPersisted());
        assertTrue(result.currentStateResult().currentStatePersisted());
        assertFalse(result.currentStateResult().snapshot().operatorActionRequired());
        assertFalse(service.getCurrentSnapshot().operatorActionRequired());
        verify(stringValueOperations).set(eq("monitor:dq:incident:ack:current"), anyString(),
                longThat(ttl -> ttl > 0L && ttl <= 600000L), eq(TimeUnit.MILLISECONDS));
        verify(stringListOperations).leftPush(eq("monitor:dq:incident:ack:audit"), anyString());
    }

    @Test
    void applyManualOverrideWithResultShouldExposeManualAuditFailureWithoutBlockingCurrentState() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sourceHealthEvidenceService = mock(SourceHealthEvidenceService.class);
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ValueOperations<String, String> stringValueOperations = valueOperations();
        ListOperations<String, String> stringListOperations = listOperations();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        when(stringRedisTemplate.opsForList()).thenReturn(stringListOperations);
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
        when(sourceHealthEvidenceService.getSourceHealth(null)).thenReturn(Map.of(
                "globalCoverage", 0.61d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 6,
                "degradedSymbols", 4,
                "activeSymbols", 10,
                "status", "DEGRADED"));
        doThrow(new IllegalStateException("redis unavailable"))
                .when(stringListOperations)
                .leftPush(eq("monitor:dq:remediation:manual:audit"), anyString());

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, stringRedisTemplate, sourceHealthEvidenceService, webSocketPushService,
                scheduledJobCoordinator, evidenceMetrics);
        ReflectionTestUtils.setField(service, "dqIncidentWindowMinutes", 15);
        ReflectionTestUtils.setField(service, "dqIncidentWarningCount", 5L);
        ReflectionTestUtils.setField(service, "dqIncidentAlertCount", 20L);
        ReflectionTestUtils.setField(service, "dqRemediationEnabled", true);
        ReflectionTestUtils.setField(service, "dqRemediationHoldMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationSymbolLimit", 3);
        ReflectionTestUtils.setField(service, "dqRemediationAuditLimit", 50);
        ReflectionTestUtils.setField(service, "dqManualOverrideAuditLimit", 50);
        ReflectionTestUtils.setField(service, "dqManualOverrideMaxHoldMs", 21_600_000L);

        DqIncidentMonitorService.DqManualOverrideCommandResult result = service.applyManualOverrideWithResult(
                new DqIncidentMonitorService.DqManualOverrideCommand(
                        "ops-amy",
                        "manual containment",
                        "INC-42",
                        "BYBIT",
                        List.of("BTC-USDT"),
                        false,
                        true,
                        300_000L));

        assertTrue(result.snapshot().active());
        assertTrue(result.manualOverridePersisted());
        assertTrue(result.manualOverrideAuditRequired());
        assertFalse(result.manualOverrideAuditPersisted());
        assertTrue(result.currentStateResult().currentStatePersisted());
        assertTrue(result.currentStateResult().remediationPlan().active());
        assertTrue(service.getCurrentManualOverride().active());
        assertTrue(service.getCurrentRemediationPlan().active());
        verify(stringValueOperations).set(eq("control:collector:dq:remediation:manual"), anyString(),
                anyLong(), eq(TimeUnit.MILLISECONDS));
        verify(stringListOperations).leftPush(eq("monitor:dq:remediation:manual:audit"), anyString());
    }

    @Test
    void releaseManualOverrideWithResultShouldExposeManualAuditFailureWithoutBlockingCurrentState() {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sourceHealthEvidenceService = mock(SourceHealthEvidenceService.class);
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ValueOperations<String, String> stringValueOperations = valueOperations();
        ListOperations<String, String> stringListOperations = listOperations();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        when(stringRedisTemplate.opsForList()).thenReturn(stringListOperations);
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
        when(sourceHealthEvidenceService.getSourceHealth(null)).thenReturn(Map.of(
                "globalCoverage", 0.61d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 6,
                "degradedSymbols", 4,
                "activeSymbols", 10,
                "status", "DEGRADED"));

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, stringRedisTemplate, sourceHealthEvidenceService, webSocketPushService,
                scheduledJobCoordinator, evidenceMetrics);
        ReflectionTestUtils.setField(service, "dqIncidentWindowMinutes", 15);
        ReflectionTestUtils.setField(service, "dqIncidentWarningCount", 5L);
        ReflectionTestUtils.setField(service, "dqIncidentAlertCount", 20L);
        ReflectionTestUtils.setField(service, "dqRemediationEnabled", true);
        ReflectionTestUtils.setField(service, "dqRemediationHoldMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationSymbolLimit", 3);
        ReflectionTestUtils.setField(service, "dqRemediationAuditLimit", 50);
        ReflectionTestUtils.setField(service, "dqManualOverrideAuditLimit", 50);
        ReflectionTestUtils.setField(service, "dqManualOverrideMaxHoldMs", 21_600_000L);

        service.applyManualOverride(new DqIncidentMonitorService.DqManualOverrideCommand(
                "ops-amy",
                "manual containment",
                "INC-42",
                "BYBIT",
                List.of("BTC-USDT"),
                false,
                true,
                300_000L));
        clearInvocations(stringValueOperations, stringListOperations, webSocketPushService);
        doThrow(new IllegalStateException("redis unavailable"))
                .when(stringListOperations)
                .leftPush(eq("monitor:dq:remediation:manual:audit"), anyString());

        DqIncidentMonitorService.DqManualOverrideCommandResult result = service.releaseManualOverrideWithResult(
                new DqIncidentMonitorService.DqManualReleaseCommand(
                        "ops-amy",
                        "manual released",
                        "INC-42"));

        assertFalse(result.snapshot().active());
        assertTrue(result.manualOverridePersisted());
        assertTrue(result.manualOverrideAuditRequired());
        assertFalse(result.manualOverrideAuditPersisted());
        assertTrue(result.currentStateResult().currentStatePersisted());
        assertFalse(service.getCurrentManualOverride().active());
        verify(stringValueOperations).set(eq("control:collector:dq:remediation:manual"), anyString(),
                anyLong(), eq(TimeUnit.MILLISECONDS));
        verify(stringListOperations).leftPush(eq("monitor:dq:remediation:manual:audit"), anyString());
    }

    @Test
    void applyCurrentStateShouldExposeCommandLifecycleAuditFailure() throws Exception {
        ClickHouseRepository clickHouseRepository = mock(ClickHouseRepository.class);
        SourceHealthEvidenceService sourceHealthEvidenceService = mock(SourceHealthEvidenceService.class);
        StringRedisTemplate stringRedisTemplate = stringRedisTemplate();
        ValueOperations<String, String> stringValueOperations = valueOperations();
        ListOperations<String, String> stringListOperations = listOperations();
        WebSocketPushService webSocketPushService = mock(WebSocketPushService.class);
        ScheduledJobCoordinator scheduledJobCoordinator = mock(ScheduledJobCoordinator.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(stringValueOperations);
        when(stringRedisTemplate.opsForList()).thenReturn(stringListOperations);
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
        when(sourceHealthEvidenceService.getSourceHealth(null)).thenReturn(Map.of(
                "globalCoverage", 0.61d,
                "minHealthyCoverage", 0.666d,
                "healthySymbols", 6,
                "degradedSymbols", 4,
                "activeSymbols", 10,
                "status", "DEGRADED"));

        DqIncidentMonitorService service = new DqIncidentMonitorService(
                clickHouseRepository, stringRedisTemplate, sourceHealthEvidenceService, webSocketPushService,
                scheduledJobCoordinator, evidenceMetrics);
        ReflectionTestUtils.setField(service, "dqIncidentWindowMinutes", 15);
        ReflectionTestUtils.setField(service, "dqIncidentWarningCount", 5L);
        ReflectionTestUtils.setField(service, "dqIncidentAlertCount", 20L);
        ReflectionTestUtils.setField(service, "dqRemediationEnabled", true);
        ReflectionTestUtils.setField(service, "dqRemediationHoldMs", 300_000L);
        ReflectionTestUtils.setField(service, "dqRemediationSymbolLimit", 3);
        ReflectionTestUtils.setField(service, "dqRemediationAuditLimit", 50);
        ReflectionTestUtils.setField(service, "dqIncidentLifecycleAuditLimit", 50);

        service.refreshInternal();
        long now = System.currentTimeMillis();
        when(stringValueOperations.get("monitor:dq:incident:ack:current")).thenReturn(OBJECT_MAPPER.valueToTree(
                new DqIncidentMonitorService.DqIncidentAcknowledgement(
                true,
                "ops-bob",
                "triaged and tracking source fallback",
                "INC-43",
                "ALERT",
                service.getCurrentSnapshot().statusReason(),
                now,
                now + 600_000L)).toString());
        clearInvocations(stringListOperations, webSocketPushService);
        doThrow(new IllegalStateException("redis unavailable"))
                .when(stringListOperations)
                .leftPush(eq("monitor:dq:incident:lifecycle:audit"), anyString());

        DqIncidentMonitorService.DqCurrentStateResult result = service.applyCurrentState("INCIDENT_ACKNOWLEDGED");

        assertTrue(result.currentStatePersisted());
        assertTrue(result.lifecycleAuditRequired());
        assertFalse(result.lifecycleAuditPersisted());
        assertFalse(result.snapshot().operatorActionRequired());
        verify(stringListOperations).leftPush(eq("monitor:dq:incident:lifecycle:audit"), anyString());
    }

    private static String captureLogs(Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(DqIncidentMonitorService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
            StringBuilder logs = new StringBuilder();
            for (ILoggingEvent event : appender.list) {
                logs.append(event.getFormattedMessage()).append('\n');
            }
            return logs.toString();
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    private static org.mockito.ArgumentMatcher<String> auditJsonMatches(Predicate<Map<String, Object>> predicate) {
        return rawJson -> {
            try {
                Map<String, Object> payload = OBJECT_MAPPER.readValue(rawJson, MAP_TYPE);
                return predicate.test(payload);
            } catch (Exception ex) {
                return false;
            }
        };
    }

    private static StringRedisTemplate stringRedisTemplate() {
        return RedisStringCommandStub.create().template();
    }

    private static String expiredManualState(DqIncidentMonitorService.DqManualOverrideSnapshot original) {
        Map<String, Object> payload = new java.util.LinkedHashMap<>(original.toMap());
        long expiry = System.currentTimeMillis() - 1L;
        payload.put("updatedAt", expiry - (original.expireAt() - original.updatedAt()));
        payload.put("expireAt", expiry);
        return com.crypto.common.control.DqControlStateJson.write(payload);
    }

    private static ValueOperations<String, String> valueOperations() {
        return RedisStringCommandStub.valueOperations();
    }

    private static ListOperations<String, String> listOperations() {
        @SuppressWarnings("unchecked")
        ListOperations<String, String> operations = mock(ListOperations.class);
        return operations;
    }
}
