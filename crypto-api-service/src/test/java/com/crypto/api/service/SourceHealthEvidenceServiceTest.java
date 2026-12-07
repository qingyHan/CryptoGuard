package com.crypto.api.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import com.crypto.api.config.SourceHealthProperties;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SourceHealthEvidenceServiceTest {

    @ParameterizedTest
    @ValueSource(strings = {"null", "-1", "1.5", "\"not-a-count\""})
    void recentTimestampDoesNotMakeInvalidMeasurementsAvailable(String count) {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("monitor:source:health:global")).thenReturn("""
                {"trackedSymbols":1,"activeSymbols":%s,"healthySymbols":1,"degradedSymbols":0,
                 "globalCoverage":1,"minHealthyCoverage":0.666,"sourceActiveSymbols":{"okx":1,"binance":0,"bybit":0},"updatedAt":%d}
                """.formatted(count, System.currentTimeMillis()));

        Map<String, Object> snapshot = new SourceHealthEvidenceService(stringRedisTemplate, new SourceHealthProperties(), new SimpleMeterRegistry())
                .getSourceHealth("okx");

        assertEquals(false, snapshot.get("available"));
        assertEquals("INVALID_MEASUREMENTS", snapshot.get("qualityStatus"));
        assertEquals("UNKNOWN", snapshot.get("status"));
        assertNull(snapshot.get("activeSymbols"));
        assertEquals(List.of(), snapshot.get("connectedSources"));
    }

    @Test
    void measuredNumericStringsArePublishedAsNumbersAndPreserveZero() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("monitor:source:health:global")).thenReturn("""
                {"trackedSymbols":"1","activeSymbols":"1","healthySymbols":"0","degradedSymbols":"1",
                 "globalCoverage":"0","minHealthyCoverage":"0.666","sourceActiveSymbols":{"okx":0,"binance":0,"bybit":0},"updatedAt":%d}
                """.formatted(System.currentTimeMillis()));
        when(valueOperations.get("monitor:source:last_seen:okx")).thenReturn(String.valueOf(System.currentTimeMillis()));

        Map<String, Object> snapshot = new SourceHealthEvidenceService(stringRedisTemplate, new SourceHealthProperties(), new SimpleMeterRegistry())
                .getSourceHealth("okx");

        assertEquals(true, snapshot.get("available"));
        assertEquals(1, snapshot.get("activeSymbols"));
        assertEquals(0.0d, snapshot.get("globalCoverage"));
        assertEquals(0, snapshot.get("connectedSourceCount"));
        assertEquals(0.0d, snapshot.get("selectedSourceCoverage"));
        assertEquals("DEGRADED", snapshot.get("status"));
    }

    @Test
    void configuredFreshnessAndDegradationPolicyDetermineTheResult() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        SourceHealthProperties properties = new SourceHealthProperties();
        properties.setStaleMs(1_000L);
        properties.setMinorDegradedRatio(0.5d);
        when(valueOperations.get("monitor:source:health:global")).thenReturn("""
                {"trackedSymbols":4,"activeSymbols":4,"healthySymbols":3,"degradedSymbols":1,
                 "globalCoverage":0.75,"minHealthyCoverage":0.666,"sourceActiveSymbols":{"okx":3,"binance":3,"bybit":3},"updatedAt":%d}
                """.formatted(System.currentTimeMillis() - 5_000L));
        SourceHealthEvidenceService service = new SourceHealthEvidenceService(stringRedisTemplate, properties, new SimpleMeterRegistry());

        assertEquals("STALE", service.getSourceHealth("okx").get("qualityStatus"));

        when(valueOperations.get("monitor:source:health:global")).thenReturn("""
                {"trackedSymbols":4,"activeSymbols":4,"healthySymbols":3,"degradedSymbols":1,
                 "globalCoverage":0.75,"minHealthyCoverage":0.666,"sourceActiveSymbols":{"okx":3,"binance":3,"bybit":3},"updatedAt":%d}
                """.formatted(System.currentTimeMillis()));
        assertEquals("HEALTHY", service.getSourceHealth("okx").get("status"));
    }

    @Test
    void freshSnapshotStillRequiresNonFutureHeartbeat() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("monitor:source:health:global")).thenReturn(
                "{\"trackedSymbols\":1,\"healthySymbols\":1,\"globalCoverage\":1,\"minHealthyCoverage\":0.666,\"activeSymbols\":1,\"degradedSymbols\":0,\"updatedAt\":" + System.currentTimeMillis()
                        + ",\"sourceActiveSymbols\":{\"okx\":1,\"binance\":0,\"bybit\":0}}");
        when(valueOperations.get("monitor:source:last_seen:okx"))
                .thenReturn(String.valueOf(System.currentTimeMillis() + 60000));
        Map<String, Object> payload = new SourceHealthEvidenceService(stringRedisTemplate, new SourceHealthProperties(), new SimpleMeterRegistry()).getSourceHealth("okx");
        assertEquals(true, payload.get("available"));
        assertEquals(List.of(), payload.get("connectedSources"));
        assertNull(payload.get("selectedSourceCoverage"));
        assertNull(payload.get("connectedSourceCount"));
        Map<?, ?> okx = (Map<?, ?>) ((Map<?, ?>) payload.get("selectedSourceConnectivity")).get("okx");
        assertNull(okx.get("connected"));
        assertNull(okx.get("stale"));
        assertNull(okx.get("lastSeenAgeMs"));
        assertEquals("FUTURE_HEARTBEAT", okx.get("qualityStatus"));
    }

    @Test
    void missingTimestampCannotBecomeCurrentHealthyEvidence() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("monitor:source:health:global"))
                .thenReturn("{\"trackedSymbols\":1,\"healthySymbols\":1,\"globalCoverage\":1,\"minHealthyCoverage\":0.666,\"activeSymbols\":1,\"degradedSymbols\":0,\"sourceActiveSymbols\":{\"okx\":1,\"binance\":0,\"bybit\":0}}");
        Map<String, Object> payload = new SourceHealthEvidenceService(stringRedisTemplate, new SourceHealthProperties(), new SimpleMeterRegistry()).getSourceHealth("okx");
        assertNull(payload.get("updatedAt"));
        assertEquals(false, payload.get("available"));
        assertEquals("UNKNOWN", payload.get("status"));
        assertEquals(List.of(), payload.get("connectedSources"));
    }

    @Test
    void expiredSnapshotAndFutureHeartbeatCannotAdvertiseConnectivity() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        long oldTime = System.currentTimeMillis() - 240_000L;
        when(valueOperations.get("monitor:source:health:global")).thenReturn(
                "{\"trackedSymbols\":1,\"healthySymbols\":1,\"globalCoverage\":1,\"minHealthyCoverage\":0.666,\"activeSymbols\":1,\"degradedSymbols\":0,\"updatedAt\":" + oldTime
                        + ",\"sourceActiveSymbols\":{\"okx\":1,\"binance\":0,\"bybit\":0}}");
        when(valueOperations.get("monitor:source:last_seen:okx"))
                .thenReturn(String.valueOf(System.currentTimeMillis() + 60000));
        Map<String, Object> payload = new SourceHealthEvidenceService(stringRedisTemplate, new SourceHealthProperties(), new SimpleMeterRegistry()).getSourceHealth("okx");
        assertEquals(oldTime, payload.get("updatedAt"));
        assertEquals(false, payload.get("available"));
        assertEquals("STALE", payload.get("qualityStatus"));
        Map<?, ?> okx = (Map<?, ?>) ((Map<?, ?>) payload.get("selectedSourceConnectivity")).get("okx");
        assertNull(okx.get("connected"));
        assertNull(okx.get("stale"));
        assertEquals("SNAPSHOT_UNAVAILABLE", okx.get("qualityStatus"));
    }

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @Test
    void getSourceHealthShouldParseJsonStringAndEnrichSelectedSources() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("monitor:source:health:global")).thenReturn("""
                {
                  "trackedSymbols": 4,
                  "updatedAt": %d,
                  "activeSymbols": 4,
                  "expectedSources": 3,
                  "healthySymbols": 3,
                  "degradedSymbols": 1,
                  "globalCoverage": 0.75,
                  "minHealthyCoverage": 0.666,
                  "sourceActiveSymbols": {"okx": 4, "binance": 0, "bybit": 2}
                }
                """.formatted(System.currentTimeMillis()));
        when(valueOperations.get("monitor:source:last_seen:okx")).thenReturn(String.valueOf(System.currentTimeMillis()));
        when(valueOperations.get("monitor:source:last_seen:binance")).thenReturn(null);

        SourceHealthEvidenceService service = new SourceHealthEvidenceService(stringRedisTemplate, new SourceHealthProperties(), new SimpleMeterRegistry());

        Map<String, Object> payload = service.getSourceHealth("okx,binance");

        assertEquals("DEGRADED", payload.get("status"));
        assertEquals("coverage-or-ratio-threshold-exceeded", payload.get("statusReason"));
        assertEquals(0.25d, (Double) payload.get("degradedRatio"), 1e-9);
        assertEquals(List.of("okx", "binance"), payload.get("selectedSources"));
        assertEquals(List.of("okx"), payload.get("connectedSources"));
        assertNull(payload.get("selectedSourceCoverage"));
        assertNull(payload.get("connectedSourceCount"));
        Map<?, ?> connectivity = (Map<?, ?>) payload.get("selectedSourceConnectivity");
        Map<?, ?> okx = (Map<?, ?>) connectivity.get("okx");
        Map<?, ?> binance = (Map<?, ?>) connectivity.get("binance");
        assertTrue((Boolean) okx.get("connected"));
        assertFalse((Boolean) okx.get("stale"));
        assertNull(binance.get("connected"));
        assertNull(binance.get("stale"));
        assertEquals("MISSING_HEARTBEAT", binance.get("qualityStatus"));
        assertNull(binance.get("lastSeenAgeMs"));
    }

    @Test
    void missingGlobalSnapshotDoesNotBorrowAnUnattributedCoverageKey() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("monitor:source:health:global")).thenReturn(null);

        SourceHealthEvidenceService service = new SourceHealthEvidenceService(stringRedisTemplate, new SourceHealthProperties(), new SimpleMeterRegistry());

        Map<String, Object> payload = service.getSourceHealth(null);

        assertEquals("UNKNOWN", payload.get("status"));
        assertNull(payload.get("updatedAt"));
        assertEquals(false, payload.get("available"));
        assertNull(payload.get("trackedSymbols"));
        assertNull(payload.get("activeSymbols"));
        assertNull(payload.get("globalCoverage"));
        assertEquals(List.of("okx", "binance", "bybit"), payload.get("selectedSources"));
        assertNull(payload.get("selectedSourceCoverage"));
        assertEquals("selectedSources", payload.get("qualityMode"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "0", "-1", "1.5", "invalid"})
    void unreadableHeartbeatLeavesConnectivityUnknownAndRecordsItsQuality(String heartbeat) {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        Map<String, Object> payload = healthWithHeartbeat(heartbeat, registry);
        Map<?, ?> okx = (Map<?, ?>) ((Map<?, ?>) payload.get("selectedSourceConnectivity")).get("okx");
        assertEquals(true, payload.get("available"));
        assertEquals(false, payload.get("connectivityAvailable"));
        assertNull(payload.get("connectedSourceCount"));
        assertNull(okx.get("connected"));
        assertNull(okx.get("stale"));
        assertEquals(1.0d, registry.get("crypto.source.health.connectivity.reads")
                .tags("source", "okx", "quality", "MISSING_HEARTBEAT", "expected", "unknown").counter().count());
    }

    @Test
    void measuredExpiredHeartbeatStillReportsConfirmedTimeoutAndZeroCoverage() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        Map<String, Object> payload = healthWithHeartbeat(String.valueOf(System.currentTimeMillis() - 240_000L), registry);
        Map<?, ?> okx = (Map<?, ?>) ((Map<?, ?>) payload.get("selectedSourceConnectivity")).get("okx");
        assertEquals(true, payload.get("connectivityAvailable"));
        assertEquals(0, payload.get("connectedSourceCount"));
        assertEquals(0.0d, payload.get("selectedSourceCoverage"));
        assertEquals(false, okx.get("connected"));
        assertEquals(true, okx.get("stale"));
        assertEquals("STALE_HEARTBEAT", okx.get("qualityStatus"));
        assertEquals(1.0d, registry.get("crypto.source.health.connectivity.reads")
                .tags("source", "okx", "quality", "STALE_HEARTBEAT", "expected", "unknown").counter().count());
    }

    private Map<String, Object> healthWithHeartbeat(String heartbeat, SimpleMeterRegistry registry) {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("monitor:source:health:global")).thenReturn("""
                {"trackedSymbols":1,"activeSymbols":1,"healthySymbols":1,"degradedSymbols":0,
                 "globalCoverage":1,"minHealthyCoverage":0.666,"sourceActiveSymbols":{"okx":1,"binance":0,"bybit":0},"updatedAt":%d}
                """.formatted(System.currentTimeMillis()));
        when(valueOperations.get("monitor:source:last_seen:okx")).thenReturn(heartbeat);
        return new SourceHealthEvidenceService(stringRedisTemplate, new SourceHealthProperties(), registry).getSourceHealth("okx");
    }

    @Test
    void sourceSelectionAndAlertScopeFollowExplicitProducerConfiguration() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("monitor:source:health:global")).thenReturn(configuredSnapshot("[\"okx\"]"));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        SourceHealthEvidenceService service = new SourceHealthEvidenceService(stringRedisTemplate, new SourceHealthProperties(), registry);

        Map<String, Object> defaults = service.getSourceHealth(null);
        assertEquals(List.of("okx"), defaults.get("selectedSources"));
        assertEquals(true, defaults.get("sourceConfigurationAvailable"));
        assertEquals(false, defaults.get("connectivityAvailable"));
        assertEquals(1.0d, registry.get("crypto.source.health.connectivity.reads")
                .tags("source", "okx", "quality", "MISSING_HEARTBEAT", "expected", "true").counter().count());

        service.getSourceHealth("binance");
        assertEquals(1.0d, registry.get("crypto.source.health.connectivity.reads")
                .tags("source", "binance", "quality", "MISSING_HEARTBEAT", "expected", "false").counter().count());
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "[\"unknown\"]", "[\"okx\",null]", "[\"okx\",\"okx\"]"})
    void malformedConfigurationCannotInventEnabledOrDisabledSources(String enabled) {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("monitor:source:health:global")).thenReturn(configuredSnapshot(enabled));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        Map<String, Object> payload = new SourceHealthEvidenceService(stringRedisTemplate, new SourceHealthProperties(), registry)
                .getSourceHealth(null);
        assertEquals(false, payload.get("sourceConfigurationAvailable"));
        assertEquals(List.of("okx", "binance", "bybit"), payload.get("selectedSources"));
        assertEquals(1.0d, registry.get("crypto.source.health.connectivity.reads")
                .tags("source", "binance", "quality", "MISSING_HEARTBEAT", "expected", "unknown").counter().count());
    }

    private String configuredSnapshot(String enabled) {
        return """
                {"trackedSymbols":1,"activeSymbols":1,"healthySymbols":1,"degradedSymbols":0,
                 "globalCoverage":1,"minHealthyCoverage":0.666,"sourceActiveSymbols":{"okx":1,"binance":0,"bybit":0},
                 "updatedAt":%d,"expectedSourceList":%s}
                """.formatted(System.currentTimeMillis(), enabled);
    }

    @Test
    void knownEmptyPlanHasNoExpectedConnectionsAndNoInventedCoverage() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("monitor:source:health:global")).thenReturn(configuredSnapshot("[]"));
        Map<String, Object> payload = new SourceHealthEvidenceService(stringRedisTemplate, new SourceHealthProperties(), new SimpleMeterRegistry())
                .getSourceHealth(null);
        assertEquals(true, payload.get("sourceConfigurationAvailable"));
        assertEquals(List.of(), payload.get("selectedSources"));
        assertEquals(0, payload.get("selectedSourceCount"));
        assertNull(payload.get("selectedSourceCoverage"));
        assertNull(payload.get("connectedSourceCount"));
    }

    @Test
    void connectivityCountersExposeZeroBeforeTheFirstObservation() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        SourceHealthEvidenceService service = new SourceHealthEvidenceService(stringRedisTemplate, new SourceHealthProperties(), registry);
        for (String expected : List.of("true", "false", "unknown")) {
            assertEquals(0.0d, registry.get("crypto.source.health.connectivity.reads")
                    .tags("source", "okx", "quality", "READ_FAILED", "expected", expected).counter().count());
        }
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("monitor:source:health:global")).thenReturn(configuredSnapshot("[\"okx\"]"));
        when(valueOperations.get("monitor:source:last_seen:okx"))
                .thenThrow(new org.springframework.data.redis.RedisConnectionFailureException("Synthetic Redis failure"));
        assertThrows(org.springframework.data.redis.RedisConnectionFailureException.class, () -> service.getSourceHealth(null));
        assertEquals(1.0d, registry.get("crypto.source.health.connectivity.reads")
                .tags("source", "okx", "quality", "READ_FAILED", "expected", "true").counter().count());
    }

    @ParameterizedTest
    @ValueSource(longs = {0L, -240_000L})
    void startupWithoutCoverageObservationsKeepsFreshHeartbeatUnknownButRetainsObservedTimeout(long heartbeatOffset) {
        long now = System.currentTimeMillis();
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("monitor:source:health:global")).thenReturn("""
                {"trackedSymbols":1,"activeSymbols":0,"healthySymbols":0,"degradedSymbols":0,
                 "globalCoverage":null,"minHealthyCoverage":0.666,"sourceActiveSymbols":{"okx":0,"binance":0,"bybit":0},
                 "updatedAt":%d,"expectedSourceList":["okx"]}
                """.formatted(now));
        when(valueOperations.get("monitor:source:last_seen:okx")).thenReturn(String.valueOf(now + heartbeatOffset));
        Map<String, Object> payload = new SourceHealthEvidenceService(stringRedisTemplate, new SourceHealthProperties(), new SimpleMeterRegistry())
                .getSourceHealth(null);
        Map<?, ?> okx = (Map<?, ?>) ((Map<?, ?>) payload.get("selectedSourceConnectivity")).get("okx");
        assertEquals("STARTING", payload.get("status"));
        assertNull(payload.get("globalCoverage"));
        if (heartbeatOffset == 0L) {
            assertNull(okx.get("connected"));
            assertNull(payload.get("connectedSourceCount"));
            assertEquals("AWAITING_MEASUREMENTS", okx.get("qualityStatus"));
        } else {
            assertEquals(false, okx.get("connected"));
            assertEquals(true, okx.get("stale"));
            assertEquals(0, payload.get("connectedSourceCount"));
            assertEquals("STALE_HEARTBEAT", okx.get("qualityStatus"));
        }
    }
}
