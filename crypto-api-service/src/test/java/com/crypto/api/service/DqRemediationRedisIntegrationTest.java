package com.crypto.api.service;

import com.crypto.common.control.DqRemediationControl;
import com.crypto.common.control.DqRemediationMeasure;
import com.crypto.api.testsupport.DqMeasureFixtures;
import com.crypto.api.config.SourceHealthProperties;
import com.crypto.api.port.outbound.RealtimeEventPublisher;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

/** 一次性 Redis 验证控制计划跨进程恢复和绝对到期，不连接项目实例。 */
@Tag("integration")
@SuppressWarnings("resource")
class DqRemediationRedisIntegrationTest {
    private enum FailedWrite { GAP_AFTER_CONTROL, CONTROL_REPLY_AFTER_APPLICATION }

    @Test
    void auditRoundTripDistinguishesNoRecordsFromCorruptStoredData() {
        try (GenericContainer<?> container = newContainer()) {
            container.start();
            var factory = new LettuceConnectionFactory(container.getHost(), container.getMappedPort(6379));
            try {
                factory.afterPropertiesSet();
                factory.start();
                var redis = new StringRedisTemplate(factory);
                var store = new DqIncidentAuditHistoryStore(redis);
                String key = "monitor:dq:remediation:audit";
                assertThat(store.read(key, 10, 50, "remediation")).isEmpty();
                Map<String, Object> record = Map.of("changeType", "UPDATED", "active", true);
                assertThat(store.append(key, record, 50, "remediation")).isTrue();
                assertThat(store.read(key, 10, 50, "remediation")).containsExactly(record);

                redis.opsForList().leftPush(key, "invalid-json");
                assertThatThrownBy(() -> store.read(key, 10, 50, "remediation"))
                        .isInstanceOf(DataRetrievalFailureException.class);
            } finally {
                factory.destroy();
            }
        }
    }

    @Test
    void damagedOwnershipRecordsCannotReleaseOrRenewTheConfirmedExecutionPlan() throws Exception {
        try (GenericContainer<?> container = newContainer()) {
            container.start();
            LettuceConnectionFactory factory = new LettuceConnectionFactory(container.getHost(), container.getMappedPort(6379));
            try {
                factory.afterPropertiesSet();
                factory.start();
                StringRedisTemplate redis = new StringRedisTemplate(factory);
                long now = System.currentTimeMillis();
                long deadline = now + 120_000L;
                var plan = new DqIncidentMonitorService.DqRemediationPlan(
                new DqRemediationControl(DqRemediationControl.PROTOCOL_VERSION,
                DqMeasureFixtures.measures("OKX", List.of("BTC-USDT"), false, false, now, deadline), "low-score", "WATCH", now, now, deadline),
                "low-score", 1L, "LOW_SCORE", List.of(), DqIncidentMonitorService.RemediationOrigin.AUTOMATIC,
                new DqRemediationEvidence(DqRemediationEvidence.Pressure.ACTIVE,
                        DqRemediationEvidence.Targets.NOT_REQUIRED, "OKX"));
                new DqIncidentCurrentStateStore(redis).persistRemediation(plan.toMap(), deadline);
                for (String key : List.of("control:collector:dq:remediation:manual", "monitor:dq:incident:ack:current")) {
                    String before = redis.opsForValue().get("control:collector:dq:remediation:current");
                    redis.opsForValue().set(key, "{\"active\":true}");
                    DqIncidentMonitorService service = restartedService(redis);
                    assertThatThrownBy(service::refreshInternal).isInstanceOf(DataAccessResourceFailureException.class);
                    assertThat(redis.opsForValue().get("control:collector:dq:remediation:current")).isEqualTo(before);
                    assertDeadline(container, deadline);
                    redis.delete(key);
                    assertThat(service.refreshInternal().currentStatePersisted()).isTrue();
                    assertThat(service.getCurrentRemediationPlan().expireAt()).isEqualTo(deadline);
                    assertDeadline(container, deadline);
                }
                String key = "control:collector:dq:remediation:current";
                redis.opsForValue().set(key, "{}");
                DqIncidentMonitorService service = restartedService(redis);
                assertThatThrownBy(service::getCurrentRemediationPlan).isInstanceOf(DataAccessResourceFailureException.class);
                assertThatThrownBy(service::refreshInternal).isInstanceOf(DataAccessResourceFailureException.class);
                assertThat(redis.opsForValue().get(key)).isEqualTo("{}");
                new DqIncidentCurrentStateStore(redis).persistRemediation(plan.toMap(), deadline);
                assertCurrentPlan(service, plan);
                assertDeadline(container, deadline);
            } finally {
                factory.destroy();
            }
        }
    }

    @Test
    void serverExpiredManualKeyProducesAnAuditWithoutReenteringControlDecisions() throws Exception {
        try (GenericContainer<?> container = newContainer()) {
            container.start();
            LettuceConnectionFactory factory = new LettuceConnectionFactory(container.getHost(), container.getMappedPort(6379));
            try {
                factory.afterPropertiesSet();
                factory.start();
                StringRedisTemplate redis = new StringRedisTemplate(factory);
                long now = System.currentTimeMillis();
                var previous = new DqIncidentMonitorService.DqManualOverrideSnapshot(true, "SUPPRESS_SYMBOLS", "SYMBOL",
                        "OKX", List.of("BTC-USDT"), false, false, "ops", "containment", "INC-1", now - 120_000L, now - 1L);
                new DqIncidentCurrentStateStore(redis).persistManualOverride(previous.toMap(), 60_000L);
                var expiry = container.execInContainer("redis-cli", "PEXPIREAT", "control:collector:dq:remediation:manual", Long.toString(previous.expireAt()));
                assertThat(expiry.getExitCode()).isZero();
                assertThat(expiry.getStdout().trim()).isEqualTo("1");
                assertThat(redis.hasKey("control:collector:dq:remediation:manual")).isFalse();
                var service = restartedService(redis);
                var runtime = (DqIncidentRuntimeState) ReflectionTestUtils.getField(service, "runtimeState");
                assertThat(runtime).isNotNull();
                runtime.observeManualOverrideForAudit(previous);
                service.acknowledgeIncident(new DqIncidentMonitorService.DqIncidentAckCommand("ops", "triaged", "INC-1", 120_000L));
                var result = service.refreshInternal();
                assertThat(result.manualOverrideExpiryAuditRequired()).isTrue();
                assertThat(result.manualOverrideExpiryAuditPersisted()).isTrue();
                assertThat(service.getCurrentManualOverride().active()).isFalse();
                assertThat(service.getCurrentRemediationPlan().active()).isFalse();
                String auditKey = "monitor:dq:remediation:manual:audit";
                assertThat(redis.opsForList().range(auditKey, 0, -1)).singleElement().asString()
                        .contains("MANUAL_EXPIRED", "INC-1", "\"operator\":\"ops\"", "\"active\":false");
                assertThat(service.refreshInternal().manualOverrideExpiryAuditRequired()).isFalse();
                assertThat(redis.opsForList().size(auditKey)).isEqualTo(1L);
            } finally {
                factory.destroy();
            }
        }
    }

    @Test
    void unknownEvidencePreservesOriginalDeadlineAcrossRefreshAndRestart() throws Exception {
        try (GenericContainer<?> container = newContainer()) {
            container.start();
            LettuceConnectionFactory factory = new LettuceConnectionFactory(container.getHost(), container.getMappedPort(6379));
            try {
                factory.afterPropertiesSet();
                factory.start();
                StringRedisTemplate redis = new StringRedisTemplate(factory);
                long now = System.currentTimeMillis();
                long deadline = now + 120_000L;
                var original = new DqIncidentMonitorService.DqRemediationPlan(
                new DqRemediationControl(DqRemediationControl.PROTOCOL_VERSION,
                DqMeasureFixtures.measures("OKX", List.of("BTC-USDT"), false, false, now, deadline), "low-dq-score", "ALERT", now, now, deadline),
                "rejected-score", 1L, "LOW_DQ_SCORE", List.of(), DqIncidentMonitorService.RemediationOrigin.AUTOMATIC,
                new DqRemediationEvidence(DqRemediationEvidence.Pressure.ACTIVE,
                        DqRemediationEvidence.Targets.NOT_REQUIRED, "OKX"));
                new DqIncidentCurrentStateStore(redis).persistRemediation(original.toMap(), deadline);
                assertDeadline(container, deadline);

                DqIncidentMonitorService service = restartedService(redis);
                assertCurrentPlan(service, original);
                for (int refresh = 0; refresh < 2; refresh++) {
                    var result = service.refreshInternal();
                    assertThat(result.currentStatePersisted()).isTrue();
                    assertThat(service.getCurrentSnapshot().status()).isEqualTo("UNKNOWN");
                    assertThat(service.getCurrentSnapshot().lifecycleStatus()).isEqualTo("MITIGATING");
                    var held = service.getCurrentRemediationPlan();
                    assertThat(held.active()).isTrue();
                    assertThat(held.incidentStatus()).isEqualTo("UNKNOWN");
                    assertThat(held.updatedAt()).isEqualTo(now);
                    assertThat(held.expireAt()).isEqualTo(deadline);
                    assertDeadline(container, deadline);
                    service = restartedService(redis);
                    assertCurrentPlan(service, held);
                }
                var manual = service.applyManualOverride(new DqIncidentMonitorService.DqManualOverrideCommand(
                        "ops", "manual containment", "INC-1", "OKX", List.of("ETH-USDT"), false, false, 120_000L));
                var acknowledgement = service.acknowledgeIncident(new DqIncidentMonitorService.DqIncidentAckCommand(
                        "ops", "investigating", "INC-1", 120_000L));
                service = restartedService(redis);
                assertThat(service.getCurrentRemediationPlan().origin()).isEqualTo(DqIncidentMonitorService.RemediationOrigin.MANUAL);
                assertThat(service.getCurrentManualOverride()).isEqualTo(manual);
                assertThat(service.getCurrentAcknowledgement()).isEqualTo(acknowledgement);
                service.releaseManualOverride(new DqIncidentMonitorService.DqManualReleaseCommand("ops", "release", "INC-1"));
                service = restartedService(redis);
                assertThat(service.getCurrentRemediationPlan().active()).isFalse();
                assertThat(service.getCurrentManualOverride().active()).isFalse();
            } finally {
                factory.destroy();
            }
        }
    }

    @ParameterizedTest
    @EnumSource(FailedWrite.class)
    void partiallyAppliedControlRetainsItsDeadlineWhenEvidenceBecomesUnknown(FailedWrite failure) throws Exception {
        try (GenericContainer<?> container = newContainer()) {
            container.start();
            LettuceConnectionFactory factory = new LettuceConnectionFactory(container.getHost(), container.getMappedPort(6379));
            try {
                factory.afterPropertiesSet();
                factory.start();
                StringRedisTemplate actualRedis = new StringRedisTemplate(factory);
                StringRedisTemplate redis = spy(actualRedis);
                var values = spy(actualRedis.opsForValue());
                doReturn(values).when(redis).opsForValue();
                AtomicBoolean failOnce = new AtomicBoolean(true);
                if (failure == FailedWrite.GAP_AFTER_CONTROL) {
                    doAnswer(call -> {
                        if (failOnce.compareAndSet(true, false)) throw new DataAccessResourceFailureException("synthetic gap failure");
                        return call.callRealMethod();
                    }).when(values).set(eq("monitor:dq:gap-report:current"), anyString(), anyLong(), any(TimeUnit.class));
                } else {
                    doAnswer(call -> {
                        RedisCallback<Boolean> command = call.getArgument(0);
                        Boolean confirmed = actualRedis.execute(command);
                        if (failOnce.compareAndSet(true, false)) throw new DataAccessResourceFailureException("synthetic lost control reply");
                        return confirmed;
                    }).when(redis).execute(org.mockito.ArgumentMatchers.<RedisCallback<Boolean>>any());
                }
                var repository = mock(ClickHouseRepository.class);
                when(repository.queryDqQuarantineSummaryByRecentMinutes(15)).thenReturn(Map.of(
                        "recent_quarantined", 1L, "min_rejected_dq_score", 0.0d, "avg_rejected_dq_score", 0.0d));
                when(repository.queryDqQuarantineExchangeSummary(15, 3)).thenReturn(List.of(Map.of("exchange", "OKX", "rejected_count", 1L)));
                when(repository.queryDqQuarantineSymbolSummaryByRecentMinutes(15, "OKX", 3))
                        .thenReturn(List.of(Map.of("std_symbol", "BTC-USDT", "rejected_count", 1L)));
                var sources = mock(SourceHealthEvidenceService.class);
                when(sources.getSourceHealth(null)).thenReturn(Map.of("available", false));
                var service = new DqIncidentMonitorService(repository, redis, sources,
                        mock(RealtimeEventPublisher.class), mock(ScheduledJobCoordinator.class),
                        new SimpleMeterRegistry());
                assertThat(service.getCurrentRemediationPlan().active()).isFalse();
                assertThat(service.refreshInternal().currentStatePersisted()).isFalse();
                var applied = new DqIncidentCurrentStateStore(actualRedis).readRemediation();
                assertThat(applied.active()).isTrue();
                assertDeadline(container, applied.expireAt());
                when(repository.queryDqQuarantineSummaryByRecentMinutes(15))
                        .thenThrow(new IllegalStateException("synthetic unknown evidence"));
                assertThat(service.refreshInternal().currentStatePersisted()).isTrue();
                assertThat(service.getCurrentRemediationPlan().active()).isTrue();
                assertThat(service.getCurrentRemediationPlan().expireAt()).isEqualTo(applied.expireAt());
                assertDeadline(container, applied.expireAt());
            } finally {
                factory.destroy();
            }
        }
    }

    @Test
    void oneExpiredMeasureDoesNotDeleteOrExtendAnIndependentLiveMeasureAcrossRestart() throws Exception {
        try (GenericContainer<?> container = newContainer()) {
            container.start();
            LettuceConnectionFactory factory = new LettuceConnectionFactory(container.getHost(), container.getMappedPort(6379));
            try {
                factory.afterPropertiesSet();
                factory.start();
                StringRedisTemplate redis = new StringRedisTemplate(factory);
                long now = System.currentTimeMillis();
                var suppression = new DqRemediationMeasure(DqRemediationMeasure.Kind.SUPPRESS_SYMBOLS,
                        "OKX", List.of("BTC-USDT"), now - 2_000L, now + 3_000L);
                var reduction = new DqRemediationMeasure(DqRemediationMeasure.Kind.REDUCE_LOAD,
                        "", List.of(), now - 1_000L, now + 120_000L);
                var plan = new DqIncidentMonitorService.DqRemediationPlan(new DqRemediationControl(2,
                        List.of(suppression, reduction), "partial evidence", "ALERT", now - 1_000L, now, reduction.expireAt()),
                        "target evidence unavailable", 23L, "LOW_DQ_SCORE", List.of(),
                        DqIncidentMonitorService.RemediationOrigin.AUTOMATIC,
                        new DqRemediationEvidence(DqRemediationEvidence.Pressure.ACTIVE,
                                DqRemediationEvidence.Targets.UNAVAILABLE, "OKX"));
                new DqIncidentCurrentStateStore(redis).persistRemediation(plan.toMap(), reduction.expireAt());
                assertCurrentPlan(restartedService(redis), plan);
                assertDeadline(container, reduction.expireAt());
                while (System.currentTimeMillis() < suppression.expireAt()) Thread.sleep(50L);
                var service = restartedService(redis);
                assertThat(service.getCurrentRemediationPlan().measures()).containsExactly(reduction);
                assertThat(redis.hasKey("control:collector:dq:remediation:current")).isTrue();
                var refreshed = service.refreshInternal();
                assertThat(refreshed.currentStatePersisted()).isTrue();
                assertThat(refreshed.remediationPlan().measures()).containsExactly(reduction);
                assertThat(refreshed.snapshot().operatorActionRequired()).isTrue();
                assertThat(restartedService(redis).getCurrentRemediationPlan().measures()).containsExactly(reduction);
                assertDeadline(container, reduction.expireAt());
            } finally {
                factory.destroy();
            }
        }
    }

    private static void assertCurrentPlan(DqIncidentMonitorService service, DqIncidentMonitorService.DqRemediationPlan expected) {
        var current = service.getCurrentRemediationPlan();
        assertThat(current).isEqualTo(expected.effectiveAt(current.control().evaluatedAt()));
    }

    private static GenericContainer<?> newContainer() {
        return new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine"))
                .withExposedPorts(6379).withLabel("cryptoguard.purpose", "disposable-dq-remediation-verification")
                .withCreateContainerCmdModifier(command -> command.getHostConfig()
                        .withMemory(128L * 1024 * 1024).withNanoCPUs(500_000_000L)
                        .withPortBindings(new PortBinding(Ports.Binding.bindIpAndPort("127.0.0.1", 0), new ExposedPort(6379))));
    }

    private static DqIncidentMonitorService restartedService(StringRedisTemplate redis) {
        ClickHouseRepository repository = mock(ClickHouseRepository.class);
        when(repository.queryDqQuarantineSummaryByRecentMinutes(15))
                .thenThrow(new IllegalStateException("synthetic unavailable evidence"));
        return new DqIncidentMonitorService(repository, redis,
                new SourceHealthEvidenceService(redis, new SourceHealthProperties(), new SimpleMeterRegistry()),
                mock(RealtimeEventPublisher.class), mock(ScheduledJobCoordinator.class),
                new SimpleMeterRegistry());
    }

    private static void assertDeadline(GenericContainer<?> redis, long deadline) throws Exception {
        var result = redis.execInContainer("redis-cli", "--raw", "PEXPIRETIME", "control:collector:dq:remediation:current");
        assertThat(result.getExitCode()).isZero();
        assertThat(Long.parseLong(result.getStdout().trim())).isEqualTo(deadline);
    }
}
