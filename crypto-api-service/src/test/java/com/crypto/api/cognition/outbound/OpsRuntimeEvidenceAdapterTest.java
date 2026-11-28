package com.crypto.api.cognition.outbound;

import com.crypto.api.port.outbound.BuildIdentityProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OpsRuntimeEvidenceAdapterTest {

    @AfterEach
    void clearInstanceId() {
        System.clearProperty("instance.id");
    }

    @Test
    void snapshotMustExposeObservedBuildAndProcessIdentity() {
        BuildIdentityProvider buildIdentity = mock(BuildIdentityProvider.class);
        when(buildIdentity.getCodeVersion()).thenReturn("1.2.3");
        when(buildIdentity.getBuildTime()).thenReturn("2026-07-30T00:00:00Z");
        System.setProperty("instance.id", "api-test-1");

        var evidence = new OpsRuntimeEvidenceAdapter(buildIdentity, "configured-observer").snapshot();

        assertEquals("java-runtime-mxbean", evidence.source());
        assertEquals("OBSERVED", evidence.provenance());
        assertTrue(evidence.observedAt() > 0);
        assertEquals("configured-observer", evidence.serviceName());
        assertEquals("1.2.3", evidence.codeVersion());
        assertEquals("2026-07-30T00:00:00Z", evidence.buildTime());
        assertEquals("api-test-1", evidence.instanceId());
        assertTrue(evidence.processStartTime() > 0);
        assertTrue(evidence.uptimeMs() >= 0);
    }

    @Test
    void unavailableOrInvalidSamplesAreNullAndRealZeroRemainsZero() {
        org.junit.jupiter.api.Assertions.assertNull(OpsRuntimeEvidenceAdapter.percentage(-1));
        org.junit.jupiter.api.Assertions.assertNull(OpsRuntimeEvidenceAdapter.percentage(Double.NaN));
        org.junit.jupiter.api.Assertions.assertNull(OpsRuntimeEvidenceAdapter.percentage(Double.POSITIVE_INFINITY));
        org.junit.jupiter.api.Assertions.assertNull(OpsRuntimeEvidenceAdapter.percentage(101));
        assertEquals(0.0, OpsRuntimeEvidenceAdapter.percentage(0));
        assertEquals(100.0, OpsRuntimeEvidenceAdapter.percentage(100));
    }
}
