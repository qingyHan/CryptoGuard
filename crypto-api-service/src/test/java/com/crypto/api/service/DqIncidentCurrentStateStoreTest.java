package com.crypto.api.service;

import com.crypto.common.control.DqRemediationControl;
import com.crypto.api.testsupport.DqMeasureFixtures;
import com.crypto.api.testsupport.RedisStringCommandStub;
import com.crypto.common.control.DqControlStateJson;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.connection.RedisStringCommands;
import org.springframework.data.redis.core.types.Expiration;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DqIncidentCurrentStateStoreTest {
    private static final long DEADLINE = Instant.parse("2030-01-01T00:00:00Z").toEpochMilli();
    private static final long ISSUED_AT = System.currentTimeMillis() - 1_000L;

    @Test
    void manualIntentAndExecutionUseTheSameCanonicalSymbolsAcrossRestore() {
        var original = new DqIncidentMonitorService.DqManualOverrideSnapshot(true, "SUPPRESS_SYMBOLS", "SYMBOL",
                "BINANCE", List.of("btcusdt", "BTC-USDT", "eth/usdc"), false, false,
                "ops", "synthetic containment", "CASE-1", ISSUED_AT, DEADLINE);
        assertEquals(List.of("BTC-USDT", "ETH-USDC"), original.suppressedSymbols());
        var store = new DqIncidentCurrentStateStore(RedisStringCommandStub.create().template());
        store.persistManualOverride(original.toMap(), DEADLINE - ISSUED_AT);
        assertEquals(original, store.readManualOverride());
        var broken = new LinkedHashMap<>(original.toMap());
        broken.put("suppressedSymbols", List.of(""));
        assertThrows(DataAccessResourceFailureException.class, () -> store.persistManualOverride(broken, DEADLINE - ISSUED_AT));
        assertEquals(original, store.readManualOverride());
    }

    @Test
    void snapshotAndGapReportKeepIndependentTenMinuteRetention() {
        var redis = RedisStringCommandStub.create();
        var store = new DqIncidentCurrentStateStore(redis.template());
        store.persistSnapshot(Map.of("status", "ALERT", "latestQuarantinedAt", Instant.EPOCH));
        store.persistGapReport(Map.of("status", "WATCH", "replayRecommended", true));
        verify(redis.template().opsForValue()).set(eq("monitor:dq:incident:current"), contains("latestQuarantinedAt"), eq(10L), eq(TimeUnit.MINUTES));
        verify(redis.template().opsForValue()).set(eq("monitor:dq:gap-report:current"), contains("replayRecommended"), eq(10L), eq(TimeUnit.MINUTES));
    }

    @Test
    void remediationRoundTripKeepsAtomicDeadlineAndAdditionalMetadata() {
        var redis = RedisStringCommandStub.create();
        var store = new DqIncidentCurrentStateStore(redis.template());
        Map<String, Object> payload = new LinkedHashMap<>(plan().toMap());
        payload.put("gapReport", Map.of("status", "WATCH"));
        store.persistRemediation(payload, DEADLINE);
        assertEquals(plan(), store.readRemediation());
        ArgumentCaptor<byte[]> key = ArgumentCaptor.forClass(byte[].class);
        ArgumentCaptor<Expiration> expiry = ArgumentCaptor.forClass(Expiration.class);
        verify(redis.commands()).set(key.capture(), any(byte[].class), expiry.capture(), eq(RedisStringCommands.SetOption.UPSERT));
        assertArrayEquals("control:collector:dq:remediation:current".getBytes(StandardCharsets.UTF_8), key.getValue());
        assertTrue(expiry.getValue().isUnixTimestamp());
        assertEquals(DEADLINE, expiry.getValue().getExpirationTimeInMilliseconds());
        assertTrue(redis.template().opsForValue().get("control:collector:dq:remediation:current").contains("gapReport"));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(booleans = false)
    void unconfirmedWritesCannotBeReportedAsSuccess(Boolean receipt) {
        var redis = RedisStringCommandStub.create();
        when(redis.commands().set(any(byte[].class), any(byte[].class), any(Expiration.class), eq(RedisStringCommands.SetOption.UPSERT))).thenReturn(receipt);
        assertThrows(DataAccessResourceFailureException.class,
                () -> new DqIncidentCurrentStateStore(redis.template()).persistRemediation(plan().toMap(), DEADLINE));
    }

    @Test
    void aConflictingDeadlineCannotReachRedis() {
        var redis = RedisStringCommandStub.create();
        assertThrows(IllegalArgumentException.class,
                () -> new DqIncidentCurrentStateStore(redis.template()).persistRemediation(plan().toMap(), DEADLINE + 1));
        verifyNoInteractions(redis.commands());
    }

    @Test
    void completeOwnershipRecordsRoundTripAndKeepTheirRetention() {
        var redis = RedisStringCommandStub.create();
        var store = new DqIncidentCurrentStateStore(redis.template());
        var manual = manual();
        var acknowledgement = acknowledgement();
        store.persistManualOverride(manual.toMap(), 300_000L);
        store.persistAcknowledgement(acknowledgement.toMap(), 600_000L);
        assertEquals(manual, store.readManualOverride());
        assertEquals(acknowledgement, store.readAcknowledgement());
        verify(redis.template().opsForValue()).set(eq("control:collector:dq:remediation:manual"), anyString(), eq(300_000L), eq(TimeUnit.MILLISECONDS));
        verify(redis.template().opsForValue()).set(eq("monitor:dq:incident:ack:current"), anyString(), eq(600_000L), eq(TimeUnit.MILLISECONDS));
    }

    @Test
    void onlyAPhysicallyAbsentKeyMeansNoRecord() {
        var redis = RedisStringCommandStub.create();
        var store = new DqIncidentCurrentStateStore(redis.template());
        assertNull(store.readRemediation());
        assertNull(store.readManualOverride());
        assertNull(store.readAcknowledgement());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "{}", "null", "[]", "{\"active\":true}", "{bad"})
    void malformedOrIncompleteRecordsCannotMasqueradeAsMissingOrIndefiniteOwnership(String json) {
        var redis = RedisStringCommandStub.create();
        when(redis.template().opsForValue().get(anyString())).thenReturn(json);
        var store = new DqIncidentCurrentStateStore(redis.template());
        assertThrows(DataAccessResourceFailureException.class, store::readRemediation);
        assertThrows(DataAccessResourceFailureException.class, store::readManualOverride);
        assertThrows(DataAccessResourceFailureException.class, store::readAcknowledgement);
    }

    @ParameterizedTest
    @ValueSource(strings = {"protocolVersion", "measures", "origin", "updatedAt", "evaluatedAt", "expireAt", "evidence"})
    void requiredPlanFieldsMustBePresentOnReadAndWrite(String field) {
        var redis = RedisStringCommandStub.create();
        var store = new DqIncidentCurrentStateStore(redis.template());
        Map<String, Object> payload = new LinkedHashMap<>(plan().toMap());
        payload.remove(field);
        when(redis.template().opsForValue().get(anyString())).thenReturn(DqControlStateJson.write(payload));
        assertThrows(DataAccessResourceFailureException.class, store::readRemediation);
        assertThrows(DataAccessResourceFailureException.class, () -> store.persistRemediation(payload, DEADLINE));
        verifyNoInteractions(redis.commands());
    }

    @Test
    void invalidOwnershipWritesFailAndParserDetailsAreNotAttachedToFailures() {
        var redis = RedisStringCommandStub.create();
        var store = new DqIncidentCurrentStateStore(redis.template());
        Map<String, Object> payload = new LinkedHashMap<>(manual().toMap());
        payload.put("expireAt", 0L);
        assertThrows(DataAccessResourceFailureException.class, () -> store.persistManualOverride(payload, 60_000L));
        payload.put("note", Map.of("internalDetail", "synthetic-private-note"));
        when(redis.template().opsForValue().get(anyString())).thenReturn(DqControlStateJson.write(payload));
        var failure = assertThrows(DataAccessResourceFailureException.class, store::readManualOverride);
        assertNull(failure.getCause());
        assertFalse(failure.getMessage().contains("synthetic-private-note"));
        Map<String, Object> ack = new LinkedHashMap<>(acknowledgement().toMap());
        ack.remove("updatedAt");
        assertThrows(DataAccessResourceFailureException.class, () -> store.persistAcknowledgement(ack, 60_000L));
        verify(redis.template().opsForValue(), never()).set(anyString(), anyString(), anyLong(), any(TimeUnit.class));
    }

    private static DqIncidentMonitorService.DqRemediationPlan plan() {
        return new DqIncidentMonitorService.DqRemediationPlan(
                new DqRemediationControl(DqRemediationControl.PROTOCOL_VERSION,
                DqMeasureFixtures.measures("OKX", List.of("BTC-USDT"), false, false, ISSUED_AT, DEADLINE), "low-score", "WATCH", ISSUED_AT, ISSUED_AT, DEADLINE),
                "low-score", 1L, "LOW_SCORE", List.of(), DqIncidentMonitorService.RemediationOrigin.AUTOMATIC,
                new DqRemediationEvidence(DqRemediationEvidence.Pressure.ACTIVE,
                        DqRemediationEvidence.Targets.NOT_REQUIRED, "OKX"));
    }

    @Test
    void futureControlOwnershipAndAcknowledgementRecordsCannotBeReadOrWrittenAsCurrentFacts() {
        var redis = RedisStringCommandStub.create();
        var store = new DqIncidentCurrentStateStore(redis.template());
        long future = System.currentTimeMillis() + 60_000L;
        Map<String, Object> control = new LinkedHashMap<>(plan().toMap());
        control.put("updatedAt", future);
        control.put("evaluatedAt", future);
        when(redis.template().opsForValue().get(anyString())).thenReturn(DqControlStateJson.write(control));
        assertThrows(DataAccessResourceFailureException.class, store::readRemediation);
        assertThrows(DataAccessResourceFailureException.class, () -> store.persistRemediation(control, DEADLINE));
        Map<String, Object> manual = new LinkedHashMap<>(manual().toMap());
        manual.put("updatedAt", future);
        when(redis.template().opsForValue().get(anyString())).thenReturn(DqControlStateJson.write(manual));
        assertThrows(DataAccessResourceFailureException.class, store::readManualOverride);
        assertThrows(DataAccessResourceFailureException.class, () -> store.persistManualOverride(manual, 60_000L));
        Map<String, Object> acknowledgement = new LinkedHashMap<>(acknowledgement().toMap());
        acknowledgement.put("updatedAt", future);
        when(redis.template().opsForValue().get(anyString())).thenReturn(DqControlStateJson.write(acknowledgement));
        assertThrows(DataAccessResourceFailureException.class, store::readAcknowledgement);
        assertThrows(DataAccessResourceFailureException.class, () -> store.persistAcknowledgement(acknowledgement, 60_000L));
        verifyNoInteractions(redis.commands());
    }

    private static DqIncidentMonitorService.DqManualOverrideSnapshot manual() {
        return new DqIncidentMonitorService.DqManualOverrideSnapshot(true, "SUPPRESS_SYMBOLS", "SYMBOL", "OKX",
                List.of("BTC-USDT"), false, false, "ops", "containment", "INC-1", ISSUED_AT, DEADLINE);
    }

    private static DqIncidentMonitorService.DqIncidentAcknowledgement acknowledgement() {
        return new DqIncidentMonitorService.DqIncidentAcknowledgement(true, "ops", "triaged", "", "WATCH", "low-score",
                ISSUED_AT, DEADLINE);
    }
}
