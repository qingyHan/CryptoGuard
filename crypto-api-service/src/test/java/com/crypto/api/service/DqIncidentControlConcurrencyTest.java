package com.crypto.api.service;

import com.crypto.common.control.DqRemediationControl;
import com.crypto.api.testsupport.DqMeasureFixtures;
import com.crypto.api.port.outbound.RealtimeEventPublisher;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.api.testsupport.RedisStringCommandStub;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.connection.RedisStringCommands;
import org.springframework.data.redis.core.types.Expiration;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DqIncidentControlConcurrencyTest {
    private enum FailedWrite { GAP_AFTER_CONTROL, CONTROL_REPLY_AFTER_APPLICATION }

    @Test
    void acknowledgementCannotRebuildAnAutomaticDeadlineFromAnOlderPublishedAlert() {
        var redis = RedisStringCommandStub.create();
        var values = redis.template().opsForValue();
        var repository = mock(ClickHouseRepository.class);
        when(repository.queryDqQuarantineSummaryByRecentMinutes(15)).thenReturn(Map.of("recent_quarantined", 20L));
        when(repository.queryDqQuarantineExchangeSummary(15, 3)).thenReturn(List.of(Map.of("exchange", "OKX", "rejected_count", 20L)));
        var service = new DqIncidentMonitorService(repository, redis.template(), mock(SourceHealthEvidenceService.class),
                mock(RealtimeEventPublisher.class), mock(ScheduledJobCoordinator.class),
                new SimpleMeterRegistry());
        assertThat(service.refreshInternal().currentStatePersisted()).isTrue();
        var original = service.getCurrentRemediationPlan();
        assertThat(service.getCurrentSnapshot().status()).isEqualTo("ALERT");
        when(repository.queryDqQuarantineSummaryByRecentMinutes(15)).thenThrow(new IllegalStateException("synthetic unknown evidence"));
        doAnswer(call -> { throw new DataAccessResourceFailureException("synthetic gap failure"); })
                .when(values).set(eq("monitor:dq:gap-report:current"), anyString(), anyLong(), any(TimeUnit.class));
        assertThat(service.refreshInternal().currentStatePersisted()).isFalse();
        assertThat(service.getCurrentSnapshot().status()).isEqualTo("ALERT");
        assertThat(service.getCurrentRemediationPlan().incidentStatus()).isEqualTo("UNKNOWN");

        var failure = assertThrows(com.crypto.api.exception.BusinessException.class,
                () -> service.acknowledgeIncident(new DqIncidentMonitorService.DqIncidentAckCommand("ops", "triaged", "INC-1", 120_000L)));
        assertThat(failure.getHttpStatus()).isEqualTo(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE);
        var held = service.getCurrentRemediationPlan();
        assertThat(held.active()).isTrue();
        assertThat(held.incidentStatus()).isEqualTo("UNKNOWN");
        assertThat(held.expireAt()).isEqualTo(original.expireAt());
    }

    @ParameterizedTest
    @EnumSource(FailedWrite.class)
    void confirmedControlSurvivesAnIncompleteGroupAndSubsequentUnknownEvidence(FailedWrite failure) {
        var redis = RedisStringCommandStub.create();
        var values = redis.template().opsForValue();
        AtomicBoolean failOnce = new AtomicBoolean(true);
        if (failure == FailedWrite.GAP_AFTER_CONTROL) {
            doAnswer(call -> {
                if (failOnce.compareAndSet(true, false)) throw new DataAccessResourceFailureException("synthetic gap failure");
                values.set(call.getArgument(0), call.getArgument(1));
                return null;
            }).when(values).set(eq("monitor:dq:gap-report:current"), anyString(), anyLong(), any(TimeUnit.class));
        } else {
            when(redis.commands().set(any(byte[].class), any(byte[].class), any(Expiration.class),
                    eq(RedisStringCommands.SetOption.UPSERT))).thenAnswer(call -> {
                values.set(new String(call.getArgument(0, byte[].class), StandardCharsets.UTF_8),
                        new String(call.getArgument(1, byte[].class), StandardCharsets.UTF_8));
                if (failOnce.compareAndSet(true, false)) throw new DataAccessResourceFailureException("synthetic lost reply");
                return true;
            });
        }
        var repository = mock(ClickHouseRepository.class);
        when(repository.queryDqQuarantineSummaryByRecentMinutes(15)).thenReturn(Map.of(
                "recent_quarantined", 1L, "min_rejected_dq_score", 0.0d, "avg_rejected_dq_score", 0.0d));
        when(repository.queryDqQuarantineExchangeSummary(15, 3)).thenReturn(List.of(Map.of("exchange", "OKX", "rejected_count", 1L)));
        when(repository.queryDqQuarantineSymbolSummaryByRecentMinutes(15, "OKX", 3))
                .thenReturn(List.of(Map.of("std_symbol", "BTC-USDT", "rejected_count", 1L)));
        var sources = mock(SourceHealthEvidenceService.class);
        when(sources.getSourceHealth(null)).thenReturn(Map.of("available", false));
        var service = new DqIncidentMonitorService(repository, redis.template(), sources,
                mock(RealtimeEventPublisher.class), mock(ScheduledJobCoordinator.class),
                new SimpleMeterRegistry());
        assertThat(service.getCurrentRemediationPlan().active()).isFalse();
        assertThat(service.refreshInternal().currentStatePersisted()).isFalse();
        var applied = new DqIncidentCurrentStateStore(redis.template()).readRemediation();
        assertThat(applied.active()).isTrue();
        when(repository.queryDqQuarantineSummaryByRecentMinutes(15)).thenThrow(new IllegalStateException("synthetic unknown evidence"));

        assertThat(service.refreshInternal().currentStatePersisted()).isTrue();
        var held = service.getCurrentRemediationPlan();
        assertThat(held.active()).isTrue();
        assertThat(held.expireAt()).isEqualTo(applied.expireAt());
        assertThat(service.getCurrentSnapshot().status()).isEqualTo("UNKNOWN");
        assertThat(service.getCurrentSnapshot().lifecycleStatus()).isEqualTo("MITIGATING");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void ownershipReadsObserveAWriteEvenWhenItsCallerDidNotReceiveConfirmation(boolean manual) {
        var redis = RedisStringCommandStub.create();
        var values = redis.template().opsForValue();
        var service = new DqIncidentMonitorService(mock(ClickHouseRepository.class), redis.template(),
                mock(SourceHealthEvidenceService.class), mock(RealtimeEventPublisher.class), mock(ScheduledJobCoordinator.class),
                new SimpleMeterRegistry());
        java.util.function.BooleanSupplier active = manual ? () -> service.getCurrentManualOverride().active()
                : () -> service.getCurrentAcknowledgement().active();
        assertThat(active.getAsBoolean()).isFalse();
        String key = manual ? "control:collector:dq:remediation:manual" : "monitor:dq:incident:ack:current";
        doAnswer(call -> {
            values.set(call.getArgument(0), call.getArgument(1));
            throw new DataAccessResourceFailureException("synthetic lost ownership reply");
        }).when(values).set(eq(key), anyString(), anyLong(), eq(TimeUnit.MILLISECONDS));
        assertThrows(DataAccessResourceFailureException.class, () -> {
            if (manual) service.applyManualOverride(new DqIncidentMonitorService.DqManualOverrideCommand(
                    "ops", "containment", "INC-1", "OKX", List.of("BTC-USDT"), false, false, 120_000L));
            else service.acknowledgeIncident(new DqIncidentMonitorService.DqIncidentAckCommand("ops", "triaged", "INC-1", 120_000L));
        });
        assertThat(active.getAsBoolean()).isTrue();
    }

    @Test
    void anOlderRefreshCannotOverwriteACompletedManualTakeover() throws Exception {
        var redis = RedisStringCommandStub.create();
        var values = redis.template().opsForValue();

        long now = System.currentTimeMillis();
        var automatic = new DqIncidentMonitorService.DqRemediationPlan(
                new DqRemediationControl(DqRemediationControl.PROTOCOL_VERSION,
                DqMeasureFixtures.measures("OKX", List.of("BTC-USDT"), false, false, now, now + 120_000L), "low-score", "ALERT", now, now, now + 120_000L),
                "low-score", 1L, "LOW_DQ_SCORE", List.of(), DqIncidentMonitorService.RemediationOrigin.AUTOMATIC,
                new DqRemediationEvidence(DqRemediationEvidence.Pressure.ACTIVE,
                        DqRemediationEvidence.Targets.NOT_REQUIRED, "OKX"));
        String planKey = "control:collector:dq:remediation:current";
        values.set(planKey, new ObjectMapper().writeValueAsString(automatic.toMap()));
        CountDownLatch refreshWriting = new CountDownLatch(1);
        CountDownLatch releaseRefresh = new CountDownLatch(1);
        CountDownLatch manualStarted = new CountDownLatch(1);
        AtomicBoolean firstWrite = new AtomicBoolean(true);
        when(redis.commands().set(any(byte[].class), any(byte[].class), any(Expiration.class),
                eq(RedisStringCommands.SetOption.UPSERT))).thenAnswer(call -> {
            if (firstWrite.compareAndSet(true, false)) {
                refreshWriting.countDown();
                assertThat(releaseRefresh.await(5, TimeUnit.SECONDS)).isTrue();
            }
            values.set(new String(call.getArgument(0, byte[].class), StandardCharsets.UTF_8),
                    new String(call.getArgument(1, byte[].class), StandardCharsets.UTF_8));
            return true;
        });
        ClickHouseRepository repository = mock(ClickHouseRepository.class);
        when(repository.queryDqQuarantineSummaryByRecentMinutes(15))
                .thenThrow(new IllegalStateException("synthetic unavailable evidence"));
        var service = new DqIncidentMonitorService(repository, redis.template(), mock(SourceHealthEvidenceService.class),
                mock(RealtimeEventPublisher.class), mock(ScheduledJobCoordinator.class),
                new SimpleMeterRegistry());
        try (var executor = Executors.newFixedThreadPool(2)) {
            var refresh = executor.submit(service::refreshInternal);
            try {
                assertThat(refreshWriting.await(5, TimeUnit.SECONDS)).isTrue();
                var manual = executor.submit(() -> {
                    manualStarted.countDown();
                    return service.applyManualOverrideWithResult(new DqIncidentMonitorService.DqManualOverrideCommand(
                            "ops", "containment", "INC-1", "OKX", List.of("ETH-USDT"), false, false, 120_000L));
                });
                assertThat(manualStarted.await(5, TimeUnit.SECONDS)).isTrue();
                assertThrows(TimeoutException.class, () -> manual.get(150, TimeUnit.MILLISECONDS));
                releaseRefresh.countDown();
                assertThat(refresh.get(5, TimeUnit.SECONDS).currentStatePersisted()).isTrue();
                assertThat(manual.get(5, TimeUnit.SECONDS).currentStateResult().currentStatePersisted()).isTrue();
                var persisted = new DqIncidentCurrentStateStore(redis.template()).readRemediation();
                assertThat(persisted.origin()).isEqualTo(DqIncidentMonitorService.RemediationOrigin.MANUAL);
                assertThat(persisted.suppressedSymbols()).containsExactly("ETH-USDT");
                var current = service.getCurrentRemediationPlan();
                assertThat(current).isEqualTo(persisted.effectiveAt(current.control().evaluatedAt()));
            } finally {
                releaseRefresh.countDown();
            }
        }
    }
}
