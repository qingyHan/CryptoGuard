package com.crypto.api.cognition.outbound;

import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CognitionPyClientTest {

    @Test
    void disabledClientShouldFailClosedAndRecordLowCardinalityRoute() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        CognitionPyClient client = new CognitionPyClient(
                new ObjectMapper(),
                "http://127.0.0.1:8090",
                false,
                1_000,
                "",
                registry);

        assertThrows(
                CognitionSidecarGateway.SidecarCallException.class,
                () -> client.delete("/api/cognition/agent/sessions/session-sensitive-value"));

        assertEquals(
                1.0d,
                registry.counter(
                        "cognition.sidecar.http.requests",
                        "method", "DELETE",
                        "route", "/api/cognition/agent/sessions/{sessionId}",
                        "outcome", "disabled").count());
    }

    @Test
    void metricRouteShouldRemoveQueryAndDynamicSessionId() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        CognitionPyClient client = new CognitionPyClient(
                new ObjectMapper(),
                "http://127.0.0.1:8090",
                false,
                1_000,
                "",
                registry);

        assertThrows(
                CognitionSidecarGateway.SidecarCallException.class,
                () -> client.get("/api/cognition/agent/sessions?userId=10001"));
        assertThrows(
                CognitionSidecarGateway.SidecarCallException.class,
                () -> client.get(
                        "/api/cognition/agent/sessions/session-sensitive-value/messages?userId=10001"));

        assertEquals(
                1.0d,
                registry.counter(
                        "cognition.sidecar.http.requests",
                        "method", "GET",
                        "route", "/api/cognition/agent/sessions",
                        "outcome", "disabled").count());
        assertEquals(
                1.0d,
                registry.counter(
                        "cognition.sidecar.http.requests",
                        "method", "GET",
                        "route", "/api/cognition/agent/sessions/{sessionId}/messages",
                        "outcome", "disabled").count());
    }
}
