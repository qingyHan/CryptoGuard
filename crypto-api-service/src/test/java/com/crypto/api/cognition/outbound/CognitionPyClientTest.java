package com.crypto.api.cognition.outbound;

import com.crypto.api.cognition.routing.CognitionPrincipalScope;

import com.crypto.cognition.port.outbound.CognitionRequestBudget;
import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    @Test
    void postStreamSendsSseHeadersAndRecordsSuccess() throws Exception {
        AtomicReference<String> accept = new AtomicReference<>();
        AtomicReference<String> caller = new AtomicReference<>();
        AtomicReference<String> token = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/cognition/agent/chat/stream", exchange -> {
            accept.set(exchange.getRequestHeaders().getFirst("Accept"));
            caller.set(exchange.getRequestHeaders().getFirst("X-Internal-Caller"));
            token.set(exchange.getRequestHeaders().getFirst("X-Internal-Token"));
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] payload = "event: done\\ndata: {\\\"version\\\":1}\\n\\n".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        server.start();
        try {
            SimpleMeterRegistry registry = new SimpleMeterRegistry();
            CognitionPyClient client = new CognitionPyClient(
                    new ObjectMapper(),
                    "http://127.0.0.1:" + server.getAddress().getPort(),
                    true,
                    1_000,
                    "internal-test-token",
                    registry);

            String response;
            try (var stream = client.postStream(
                    "/api/cognition/agent/chat/stream", Map.of("requestId", "request-0001")).body()) {
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                client.transferStream(stream, output);
                response = output.toString(StandardCharsets.UTF_8);
            }

            assertEquals("text/event-stream", accept.get());
            assertEquals("crypto-api", caller.get());
            assertEquals("internal-test-token", token.get());
            assertEquals("{\"requestId\":\"request-0001\"}", requestBody.get());
            assertEquals("event: done\\ndata: {\\\"version\\\":1}\\n\\n", response);
            assertEquals(
                    1.0d,
                    registry.counter(
                            "cognition.sidecar.http.requests",
                            "method", "POST_STREAM",
                            "route", "/api/cognition/agent/chat/stream",
                            "outcome", "accepted").count());
            assertEquals(
                    1L,
                    registry.timer(
                            "cognition.sidecar.stream.lifecycle",
                            "outcome", "completed").count());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void postStreamPropagatesInheritedDeadlineAndTransfersTerminalFrameAfterItExpires() throws Exception {
        AtomicReference<String> deadline = new AtomicReference<>();
        CountDownLatch finish = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String frames = "event: error\ndata: {}\n\nevent: done\ndata: {}\n\n";
        server.createContext("/stream", exchange -> {
            try (exchange) {
                deadline.set(exchange.getRequestHeaders().getFirst(CognitionRequestBudget.HEADER));
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, 0);
                var body = exchange.getResponseBody();
                body.write(": open\n\n".getBytes(StandardCharsets.UTF_8));
                body.flush();
                if (finish.await(6, TimeUnit.SECONDS)) {
                    body.write(frames.getBytes(StandardCharsets.UTF_8));
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try {
            var client = new CognitionPyClient(new ObjectMapper(),
                    "http://127.0.0.1:" + server.getAddress().getPort(), true,
                    6_000, 5_000, 6_000, 3_000, "internal-test-token", "", new SimpleMeterRegistry());
            var inherited = CognitionRequestBudget.start(Duration.ofSeconds(2));
            var restore = inherited.bind();
            try (var stream = client.postStream("/stream", Map.of()).body()) {
                assertEquals(inherited.wireValue(), deadline.get());
                long waitMs = Long.parseLong(deadline.get()) - System.currentTimeMillis() + 100;
                Thread.sleep(Math.max(0L, waitMs));
                assertThrows(CognitionRequestBudget.Expired.class, inherited::requireTime);
                finish.countDown();
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                client.transferStream(stream, output);
                assertEquals(": open\n\n" + frames, output.toString(StandardCharsets.UTF_8));
            } finally {
                restore.run();
            }
        } finally {
            finish.countDown();
            server.stop(0);
        }
    }

    @ParameterizedTest
    @CsvSource({"250, 5000, 504", "5000, 250, -1"})
    void postStreamDistinguishesWorkDeadlineFromIndependentHandshakeTimeout(
            long workMs, long handshakeMs, int expectedStatus) throws Exception {
        CountDownLatch finish = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/stream", exchange -> {
            try (exchange) {
                finish.await(6, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try {
            var client = new CognitionPyClient(new ObjectMapper(),
                    "http://127.0.0.1:" + server.getAddress().getPort(), true,
                    6_000, workMs, handshakeMs, 3_000, "internal-test-token", "", new SimpleMeterRegistry());

            long startedNanos = System.nanoTime();
            var failure = assertThrows(CognitionPyClient.CognitionPyException.class,
                    () -> client.postStream("/stream", Map.of()));

            assertEquals(expectedStatus, failure.getStatusCode());
            if (expectedStatus == 504) {
                assertEquals(CognitionRequestBudget.DEADLINE_EXCEEDED_CODE, failure.getReason());
            }
            assertTrue(System.nanoTime() - startedNanos < Duration.ofSeconds(4).toNanos());
        } finally {
            finish.countDown();
            server.stop(0);
        }
    }

    @Test
    void principalContextHeaderUsesCanonicalHmacEnvelope() throws Exception {
        AtomicReference<String> principal = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/cognition/agent/chat", exchange -> {
            principal.set(exchange.getRequestHeaders().getFirst("X-Cognition-Principal"));
            byte[] payload = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        server.start();
        try {
            String secret = "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-ABcdefgh";
            CognitionPyClient client = new CognitionPyClient(
                    new ObjectMapper(),
                    "http://127.0.0.1:" + server.getAddress().getPort(),
                    true,
                    1_000,
                    "internal-test-token",
                    secret,
                    new SimpleMeterRegistry());
            long issuedAt = Instant.now().getEpochSecond();

            client.post("/api/cognition/agent/chat", Map.of("query", "hello"),
                    new CognitionPyClient.PrincipalContext(
                            "request-0001", "USER", 1001L, 8L, CognitionPrincipalScope.CHAT, issuedAt, issuedAt + 90));

            assertEquals(2, principal.get().split("\\.").length);
            String encodedPayload = principal.get().split("\\.")[0];
            encodedPayload += "=".repeat((4 - encodedPayload.length() % 4) % 4);
            var signedPayload = new ObjectMapper().readTree(
                    new String(java.util.Base64.getUrlDecoder().decode(encodedPayload), StandardCharsets.UTF_8));
            assertEquals("USER", signedPayload.path("principalType").asText());
            assertEquals(8L, signedPayload.path("tenantId").asLong());
            assertEquals("agent.chat", signedPayload.path("scope").asText());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void postStreamPreservesStableReasonAndRetryAfterOnClientConflict() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/cognition/agent/chat/stream", exchange -> {
            byte[] payload = "{\"detail\":\"chat_turn_in_progress\"}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Retry-After", "17");
            exchange.sendResponseHeaders(409, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        server.start();
        try {
            CognitionPyClient client = new CognitionPyClient(
                    new ObjectMapper(),
                    "http://127.0.0.1:" + server.getAddress().getPort(),
                    true,
                    1_000,
                    "",
                    new SimpleMeterRegistry());

            CognitionPyClient.CognitionPyException error = assertThrows(
                    CognitionPyClient.CognitionPyException.class,
                    () -> client.postStream("/api/cognition/agent/chat/stream", Map.of()));

            assertEquals(409, error.getStatusCode());
            assertEquals("chat_turn_in_progress", error.getReason());
            assertEquals("17", error.getRetryAfter());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void postStreamDoesNotExposeArbitraryUpstreamBodyAsReason() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/cognition/agent/chat/stream", exchange -> {
            byte[] payload = "upstream stack trace".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(503, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        server.start();
        try {
            CognitionPyClient client = new CognitionPyClient(
                    new ObjectMapper(),
                    "http://127.0.0.1:" + server.getAddress().getPort(),
                    true,
                    1_000,
                    "",
                    new SimpleMeterRegistry());

            CognitionPyClient.CognitionPyException error = assertThrows(
                    CognitionPyClient.CognitionPyException.class,
                    () -> client.postStream("/api/cognition/agent/chat/stream", Map.of()));

            assertNull(error.getReason());
            assertNull(error.getRetryAfter());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void transferStreamFailsWhenUpstreamBodyStalls() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        CognitionPyClient client = new CognitionPyClient(
                new ObjectMapper(),
                "http://127.0.0.1:8090",
                true,
                1_000,
                50,
                "",
                registry);
        InputStream stalled = new InputStream() {
            @Override
            public int read() throws java.io.IOException {
                try {
                    Thread.sleep(10_000);
                    return -1;
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new java.io.IOException("interrupted", exception);
                }
            }
        };

        assertThrows(
                SocketTimeoutException.class,
                () -> client.transferStream(stalled, new ByteArrayOutputStream()));
        assertEquals(
                1L,
                registry.timer(
                        "cognition.sidecar.stream.lifecycle",
                        "outcome", "timeout").count());
    }

    @Test
    void transferStreamRecordsDownstreamCancellationSeparately() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        CognitionPyClient client = new CognitionPyClient(
                new ObjectMapper(),
                "http://127.0.0.1:8090",
                true,
                1_000,
                "",
                registry);
        InputStream input = new java.io.ByteArrayInputStream("event: delta\n\n".getBytes(StandardCharsets.UTF_8));
        java.io.OutputStream output = new java.io.OutputStream() {
            @Override
            public void write(int value) throws java.io.IOException {
                throw new java.io.IOException("browser disconnected");
            }

            @Override
            public void write(byte[] bytes, int offset, int length) throws java.io.IOException {
                throw new java.io.IOException("browser disconnected");
            }
        };

        assertThrows(java.io.IOException.class, () -> client.transferStream(input, output));

        assertEquals(
                1L,
                registry.timer(
                        "cognition.sidecar.stream.lifecycle",
                        "outcome", "downstream_cancelled").count());
    }

    @Test
    void downstreamFailureClosesRealUpstreamHttpConnection() throws Exception {
        var downstreamFailed = new java.util.concurrent.CountDownLatch(1);
        var upstreamDisconnected = new java.util.concurrent.CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/stream", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            try {
                exchange.getResponseBody().write(": heartbeat\n\n".getBytes(StandardCharsets.UTF_8));
                exchange.getResponseBody().flush();
                if (!downstreamFailed.await(5, TimeUnit.SECONDS)) return;
                // 在下游失败后继续写入，验证真实HTTP连接关闭而非仅调用内存流close。
                byte[] heartbeat = new byte[8192];
                for (int i = 0; i < 1024; i++) {
                    exchange.getResponseBody().write(heartbeat);
                    exchange.getResponseBody().flush();
                }
            } catch (java.io.IOException expectedDisconnect) {
                upstreamDisconnected.countDown();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            SimpleMeterRegistry registry = new SimpleMeterRegistry();
            CognitionPyClient client = new CognitionPyClient(new ObjectMapper(),
                    "http://127.0.0.1:" + server.getAddress().getPort(), true, 1_000, "", registry);
            InputStream upstream = client.postStream("/stream", Map.of()).body();
            java.io.OutputStream disconnectedBrowser = new java.io.OutputStream() {
                @Override
                public void write(int value) throws java.io.IOException {
                    downstreamFailed.countDown();
                    throw new java.io.IOException("browser disconnected");
                }
            };
            assertThrows(java.io.IOException.class,
                    () -> client.transferStream(upstream, disconnectedBrowser));
            assertTrue(upstreamDisconnected.await(5, TimeUnit.SECONDS),
                    "关闭下游后必须关闭真实上游HTTP连接");
            assertEquals(1L, registry.timer("cognition.sidecar.stream.lifecycle",
                    "outcome", "downstream_cancelled").count());
            assertEquals(0L, registry.timer("cognition.sidecar.stream.lifecycle",
                    "outcome", "completed").count());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void transferStreamRecordsCloseFailureInsteadOfCompletion() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        CognitionPyClient client = new CognitionPyClient(
                new ObjectMapper(), "http://127.0.0.1:8090", true, 1_000, "", registry);
        InputStream input = new java.io.ByteArrayInputStream(new byte[0]) {
            @Override
            public void close() throws java.io.IOException {
                throw new java.io.IOException("upstream close failed");
            }
        };

        assertThrows(java.io.IOException.class,
                () -> client.transferStream(input, new ByteArrayOutputStream()));

        assertEquals(0L, registry.timer(
                "cognition.sidecar.stream.lifecycle", "outcome", "completed").count());
        assertEquals(1L, registry.timer(
                "cognition.sidecar.stream.lifecycle", "outcome", "close_failure").count());
    }

    @ParameterizedTest
    @CsvSource({"5000, -1", "800, 504"})
    void postStreamEnforcesTotalDeadlineForDrippingErrorBody(long workMs, int expectedStatus) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/cognition/agent/chat/stream", exchange -> {
            exchange.sendResponseHeaders(503, 0);
            try (var body = exchange.getResponseBody()) {
                for (int index = 0; index < 20; index++) {
                    body.write('x');
                    body.flush();
                    Thread.sleep(150L);
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            } catch (java.io.IOException ignored) {
                // The client closes the body when its total deadline expires.
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            CognitionPyClient client = new CognitionPyClient(
                    new ObjectMapper(),
                    "http://127.0.0.1:" + server.getAddress().getPort(),
                    true,
                    1_000,
                    workMs,
                    1_000,
                    3_000,
                    "internal-test-token",
                    "",
                    new SimpleMeterRegistry());

            long startedNanos = System.nanoTime();
            CognitionPyClient.CognitionPyException error = assertThrows(
                    CognitionPyClient.CognitionPyException.class,
                    () -> client.postStream("/api/cognition/agent/chat/stream", Map.of()));
            long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);

            assertEquals(expectedStatus, error.getStatusCode());
            if (expectedStatus == 504) {
                assertEquals(CognitionRequestBudget.DEADLINE_EXCEEDED_CODE, error.getReason());
            }
            org.junit.jupiter.api.Assertions.assertTrue(elapsedMillis < 2_500L,
                    "dripping error body exceeded the total timeout: " + elapsedMillis + "ms");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void postStreamClosesNonSuccessBodyAndRecordsFailure() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/cognition/agent/chat/stream", exchange -> {
            byte[] payload = "sidecar unavailable".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(503, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        server.start();
        try {
            SimpleMeterRegistry registry = new SimpleMeterRegistry();
            CognitionPyClient client = new CognitionPyClient(
                    new ObjectMapper(),
                    "http://127.0.0.1:" + server.getAddress().getPort(),
                    true,
                    1_000,
                    "",
                    registry);

            CognitionPyClient.CognitionPyException error = assertThrows(
                    CognitionPyClient.CognitionPyException.class,
                    () -> client.postStream("/api/cognition/agent/chat/stream", Map.of()));

            assertEquals(503, error.getStatusCode());
            assertEquals(
                    1.0d,
                    registry.counter(
                            "cognition.sidecar.http.requests",
                            "method", "POST_STREAM",
                            "route", "/api/cognition/agent/chat/stream",
                            "outcome", "failure").count());
        } finally {
            server.stop(0);
        }
    }
}
