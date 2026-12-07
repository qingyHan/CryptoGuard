package com.crypto.api.service;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CollectorLoadProfileObservationTest {
    @Test
    void aReceiptMustBeCompleteTypedAndObservedAfterTheCommandWithoutFutureTime() {
        Map<String, Object> receipt = new LinkedHashMap<>(Map.of("outcome", "unchanged", "runtimeConsistent", true,
                "desiredApplied", true, "originalFailureStage", "", "rollbackFailureStage", "", "observedAt", 10_000L));
        assertTrue(CollectorLoadProfileObservation.read(receipt).confirms(10_000L, 9_000L));
        assertFalse(CollectorLoadProfileObservation.read(receipt).confirms(9_999L, 9_000L));
        assertFalse(CollectorLoadProfileObservation.read(receipt).confirms(10_000L, 10_001L));
        for (String field : receipt.keySet()) {
            Map<String, Object> incomplete = new LinkedHashMap<>(receipt);
            incomplete.remove(field);
            assertFalse(CollectorLoadProfileObservation.read(incomplete).confirms(10_000L, 0L), field);
        }
        for (Map.Entry<String, Object> invalid : Map.<String, Object>of("runtimeConsistent", "true",
                "desiredApplied", "true", "observedAt", "10000", "outcome", 1).entrySet()) {
            Map<String, Object> malformed = new LinkedHashMap<>(receipt);
            malformed.put(invalid.getKey(), invalid.getValue());
            assertFalse(CollectorLoadProfileObservation.read(malformed).confirms(10_000L, 0L));
        }
        assertFalse(CollectorLoadProfileObservation.read(null).confirms(10_000L, 0L));
    }

    @Test
    void aSuccessfulRollbackIsConsistentButNeverConfirmsTheRequestedTarget() {
        var receipt = CollectorLoadProfileObservation.read(Map.of("outcome", "rolled_back", "runtimeConsistent", true,
                "desiredApplied", false, "originalFailureStage", "target_switch", "rollbackFailureStage", "", "observedAt", 10_000L));
        assertTrue(receipt.runtimeConsistent());
        assertFalse(receipt.confirms(10_000L, 9_000L));
        var inconsistent = new CollectorLoadProfileObservation(CollectorLoadProfileObservation.Outcome.APPLIED,
                false, true, "", "", 10_000L);
        assertFalse(inconsistent.confirms(10_000L, 9_000L));
    }
}
