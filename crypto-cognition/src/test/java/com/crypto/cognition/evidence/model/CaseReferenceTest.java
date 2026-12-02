package com.crypto.cognition.evidence.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

class CaseReferenceTest {
    @Test
    void retriesReuseTheSameIdentityWhileAnotherTenantOrFactRevisionDoesNot() {
        var reference = new CaseReference(1, "alert-1", 3);
        assertEquals(reference.caseId(), new CaseReference(1, "alert-1", 3).caseId());
        assertNotEquals(reference.caseId(), new CaseReference(2, "alert-1", 3).caseId());
        assertNotEquals(reference.caseId(), new CaseReference(1, "alert-1", 4).caseId());
        assertNotEquals(reference.caseId(), new CaseReference(1, "alert-2", 3).caseId());
        assertTrue(reference.caseId().matches("[a-f0-9]{64}"));
        assertThrows(IllegalArgumentException.class, () -> new CaseReference(0, "alert-1", 3));
        assertThrows(IllegalArgumentException.class, () -> new CaseReference(1, "alert-1", 0));
        assertThrows(IllegalArgumentException.class, () -> new CaseReference(1, "alert\n1", 3));
        assertThrows(IllegalArgumentException.class, () -> new CaseReference(1, "x".repeat(129), 3));
    }

    @ParameterizedTest
    @CsvSource(value = {"1,7,false,true", "1,8,false,false", "1,NULL,false,true", "1,8,true,true",
            "2,7,false,false", "2,NULL,false,false", "2,8,true,false", "2,NULL,true,false", "1,0,true,false"},
            nullValues = "NULL")
    void originalAnchorRequiresTheAuthenticatedTenantAndOriginalResourceVisibility(
            long resourceTenant, Long ownerId, boolean admin, boolean expected) {
        assertEquals(expected, new CaseReader(1, 7, admin).canRead(new CaseReference(resourceTenant, "alert-1", 1), ownerId));
    }

    @Test
    void theNarrativeWireDoesNotCarryAuthorityOrPrivateScope() {
        var mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        var event = MarketEvent.builder().eventId("alert-1").symbol("BTC-USDT")
                .triggerTime(LocalDateTime.of(2026, 12, 1, 12, 0))
                .caseReference(new CaseReference(1, "alert-1", 3)).caseOwnerId(7L)
                .caseReader(new CaseReader(1, 9, true)).build();
        var wire = mapper.valueToTree(event);
        assertFalse(wire.has("caseReference"));
        assertFalse(wire.has("caseReader"));
        assertFalse(wire.has("caseOwnerId"));
        assertEquals("alert-1", wire.path("eventId").asText());
    }
}
