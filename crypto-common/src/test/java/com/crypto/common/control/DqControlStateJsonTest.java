package com.crypto.common.control;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import static org.junit.jupiter.api.Assertions.*;

class DqControlStateJsonTest {
    private static final DqRemediationControl CONTROL = new DqRemediationControl(2,
            List.of(new DqRemediationMeasure(DqRemediationMeasure.Kind.SUPPRESS_SYMBOLS, "OKX",
                    List.of("BTC-USDT"), 1_000L, 60_000L)), "low-score", "WATCH", 1_000L, 1_000L, 60_000L);

    @Test
    void completeControlsRoundTripAndRequireEveryAuthoritativeField() throws Exception {
        Map<String, Object> payload = payload();
        payload.put("incidentLifecycleStatus", "MITIGATING");
        payload.put("futureMetadata", Map.of("display", "value"));
        assertEquals(CONTROL, read(payload));
        for (String field : payload().keySet()) {
            Map<String, Object> incomplete = payload();
            incomplete.remove(field);
            assertThrows(IllegalArgumentException.class, () -> read(incomplete), field);
        }
    }

    @ParameterizedTest
    @MethodSource("invalidFields")
    void valuesAreNotCoercedOrGivenDefaults(String field, Object value) throws Exception {
        Map<String, Object> payload = payload();
        payload.put(field, value);
        var failure = assertThrows(IllegalArgumentException.class, () -> read(payload));
        assertNull(failure.getCause());
    }

    static Stream<Arguments> invalidFields() {
        return Stream.of(Arguments.of("protocolVersion", null), Arguments.of("protocolVersion", "2"),
                Arguments.of("protocolVersion", 1), Arguments.of("protocolVersion", true),
                Arguments.of("expireAt", "60000"), Arguments.of("expireAt", 60000.5), Arguments.of("expireAt", 0),
                Arguments.of("expireAt", 1000), Arguments.of("updatedAt", -1), Arguments.of("updatedAt", 2000),
                Arguments.of("evaluatedAt", 999), Arguments.of("evaluatedAt", null),
                Arguments.of("measures", "BTC-USDT"), Arguments.of("measures", List.of(42)),
                Arguments.of("measures", List.of(Map.of("kind", "SUPPRESS_SYMBOLS"))));
    }

    @Test
    void nestedMeasuresRejectMissingFieldsInvalidScopesAndIndefiniteLifetimes() throws Exception {
        Map<String, Object> measure = new ObjectMapper().readValue(DqControlStateJson.write(CONTROL.measures().getFirst()),
                new TypeReference<Map<String, Object>>() {});
        for (String field : measure.keySet()) {
            Map<String, Object> incomplete = new LinkedHashMap<>(measure);
            incomplete.remove(field);
            Map<String, Object> payload = payload();
            payload.put("measures", List.of(incomplete));
            assertThrows(IllegalArgumentException.class, () -> read(payload), field);
        }
        for (Map.Entry<String, Object> invalid : Map.<String, Object>of("kind", 1, "exchange", 42,
                "suppressedSymbols", List.of(42), "issuedAt", "1000", "expireAt", 0L).entrySet()) {
            Map<String, Object> malformed = new LinkedHashMap<>(measure);
            malformed.put(invalid.getKey(), invalid.getValue());
            Map<String, Object> payload = payload();
            payload.put("measures", List.of(malformed));
            assertThrows(IllegalArgumentException.class, () -> read(payload));
        }
        assertThrows(IllegalArgumentException.class, () -> new DqRemediationMeasure(
                DqRemediationMeasure.Kind.SUPPRESS_SYMBOLS, "OKX", List.of(), 1000L, 60000L));
        assertThrows(IllegalArgumentException.class, () -> new DqRemediationMeasure(
                DqRemediationMeasure.Kind.PAUSE_EXCHANGE, "", List.of(), 1000L, 60000L));
        assertThrows(IllegalArgumentException.class, () -> new DqRemediationMeasure(
                DqRemediationMeasure.Kind.REDUCE_LOAD, "OKX", List.of(), 1000L, 60000L));
    }

    @Test
    void eachMeasureExpiresIndependentlyAndDisplaySummariesCannotChangeExecution() throws Exception {
        var reduction = new DqRemediationMeasure(DqRemediationMeasure.Kind.REDUCE_LOAD, "", List.of(), 2_000L, 120_000L);
        var plan = new DqRemediationControl(2, List.of(CONTROL.measures().getFirst(), reduction), "partial evidence",
                "ALERT", 2_000L, 2_000L, 120_000L);
        Map<String, Object> payload = new LinkedHashMap<>(plan.toMap());
        payload.put("active", false);
        payload.put("exchange", "BYBIT");
        payload.put("expireAt", 120_000L);
        var decoded = read(payload);
        assertEquals(List.of("BTC-USDT"), decoded.suppressedSymbolsFor("OKX"));
        assertTrue(decoded.suppressedSymbolsFor("BYBIT").isEmpty());
        var atFirstExpiry = decoded.effectiveAt(60_000L);
        assertEquals(List.of(reduction), atFirstExpiry.measures());
        assertEquals(2_000L, atFirstExpiry.measures().getFirst().issuedAt());
        assertTrue(atFirstExpiry.forceLoadShedding());
        assertFalse(atFirstExpiry.effectiveAt(120_000L).active());
    }

    @Test
    void duplicatesTrailingTokensAndEmptyRecordsAreInvalid() {
        String json = DqControlStateJson.write(CONTROL);
        assertThrows(IllegalArgumentException.class, () -> DqControlStateJson.read(json + " {}", DqRemediationControl.class));
        assertThrows(IllegalArgumentException.class, () -> DqControlStateJson.read(json.replaceFirst("\\{", "{\"protocolVersion\":2,"), DqRemediationControl.class));
        for (String invalid : List.of("", " ", "{}", "[]", "null")) {
            assertThrows(IllegalArgumentException.class, () -> DqControlStateJson.read(invalid, DqRemediationControl.class));
        }
    }

    @Test
    void futureIssuedMeasuresAndFuturePublishedSnapshotsAreNotEffectiveObservations() throws Exception {
        var futureMeasure = new LinkedHashMap<String, Object>();
        futureMeasure.put("kind", "SUPPRESS_SYMBOLS");
        futureMeasure.put("exchange", "OKX");
        futureMeasure.put("suppressedSymbols", List.of("BTC-USDT"));
        futureMeasure.put("issuedAt", 10_000L);
        futureMeasure.put("expireAt", 60_000L);
        Map<String, Object> payload = payload();
        payload.put("measures", List.of(futureMeasure));
        assertThrows(IllegalArgumentException.class, () -> read(payload));
        assertThrows(IllegalArgumentException.class, () -> CONTROL.effectiveAt(999L));
    }

    private static DqRemediationControl read(Map<String, Object> payload) {
        return DqControlStateJson.read(DqControlStateJson.write(payload), DqRemediationControl.class);
    }

    private static Map<String, Object> payload() throws Exception {
        return new LinkedHashMap<>(new ObjectMapper().readValue(DqControlStateJson.write(CONTROL),
                new TypeReference<Map<String, Object>>() {}));
    }
}
