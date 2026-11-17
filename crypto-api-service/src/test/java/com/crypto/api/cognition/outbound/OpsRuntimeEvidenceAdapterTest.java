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

        var evidence = new OpsRuntimeEvidenceAdapter(buildIdentity).snapshot("crypto-api-service");

        assertEquals("java-runtime-mxbean", evidence.source());
        assertEquals("OBSERVED", evidence.provenance());
        assertTrue(evidence.observedAt() > 0);
        assertEquals("crypto-api-service", evidence.serviceName());
        assertEquals("1.2.3", evidence.codeVersion());
        assertEquals("2026-07-30T00:00:00Z", evidence.buildTime());
        assertEquals("api-test-1", evidence.instanceId());
        assertTrue(evidence.processStartTime() > 0);
        assertTrue(evidence.uptimeMs() >= 0);
    }
}
