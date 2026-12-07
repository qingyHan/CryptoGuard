package com.crypto.api.cognition.outbound;

import com.clickhouse.client.ClickHouseConfig;
import com.clickhouse.client.ClickHouseSocketFactory;
import com.crypto.cognition.evidence.model.CaseReader;
import com.crypto.cognition.port.outbound.CognitionRequestBudget;
import com.crypto.cognition.port.outbound.NarrativeReportStore.ArchiveOutcomeUnknown;
import com.crypto.cognition.report.NarrativeReportResult;
import com.crypto.cognition.report.NarrativeReportType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.apache.hc.client5.http.socket.PlainConnectionSocketFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ClickHouseReportArchiveTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private HttpServer server;
    private ClickHouseReportArchive archive;

    @BeforeEach
    void startLoopback() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        archive = new ClickHouseReportArchive("jdbc:clickhouse://127.0.0.1:" + server.getAddress().getPort()
                + "/report_fixture?serverTimezone=UTC&ahc_retry_on_failure=true", "fixture_writer", "synthetic", mapper);
    }

    @AfterEach
    void closeLoopback() {
        archive.close();
        server.stop(0);
    }

    @Test
    void sendsOneSynchronousArchiveWithTheConfiguredIdentityAndEscapedRow() throws Exception {
        var captured = new AtomicReference<Request>();
        server.createContext("/", exchange -> {
            try (exchange) {
                captured.set(new Request(exchange.getRequestHeaders().getFirst("X-ClickHouse-Database"),
                        exchange.getRequestHeaders().getFirst("Authorization"), exchange.getRequestURI().getRawQuery(),
                        new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
                respond(exchange, "report-fixture", "1", "");
            }
        });
        server.start();

        var report = report();
        archive.save(report, CognitionRequestBudget.start(Duration.ofSeconds(5)));

        var request = captured.get();
        assertNotNull(request);
        assertEquals("report_fixture", request.database());
        assertTrue(request.query().contains("query_id=report-fixture"));
        assertTrue(request.query().contains("wait_end_of_query=1"));
        assertEquals("Basic " + Base64.getEncoder().encodeToString("fixture_writer:synthetic".getBytes(StandardCharsets.UTF_8)),
                request.authorization());
        assertTrue(request.body().contains("async_insert=0"));
        assertTrue(request.body().contains("FORMAT JSONEachRow"));
        var record = mapper.readTree(request.body().substring(request.body().indexOf('{')));
        assertEquals(report.getContent(), record.get("content").asText());
        assertEquals(report.getSeverityDistributionJson(), record.get("severity_distribution").asText());
        assertEquals("2026-12-04T09:00:00.123Z", record.get("window_end").asText());
        assertEquals(3, record.get("tenant_id").asLong());
        assertEquals(7, record.get("user_id").asLong());
        assertEquals(1, record.get("tenant_admin").asInt());
        assertEquals(1, record.get("truncated").asInt());
    }

    @Test
    void expiryBeforeSendingLeavesTheArchiveUntouched() {
        var requests = new AtomicInteger();
        server.createContext("/", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                exchange.sendResponseHeaders(200, -1);
            }
        });
        server.start();

        assertThrows(CognitionRequestBudget.Expired.class,
                () -> archive.save(report(), CognitionRequestBudget.start(Duration.ZERO)));
        assertEquals(0, requests.get());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void stoppingDuringClientPreparationPreventsSendingAfterTheFactoryReturns(boolean shutdown) throws Exception {
        var requests = new AtomicInteger();
        server.createContext("/", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                exchange.sendResponseHeaders(200, -1);
            }
        });
        server.start();
        archive.close();
        archive = new ClickHouseReportArchive("jdbc:clickhouse://127.0.0.1:" + server.getAddress().getPort()
                + "/report_fixture?custom_socket_factory=" + GatedSocketFactory.class.getName(), "fixture_writer", "synthetic", mapper);
        var gate = new Preparation();
        GatedSocketFactory.gate.set(gate);
        var budget = Duration.ofSeconds(shutdown ? 15 : 2);
        var call = new FutureTask<>(() -> assertThrows(CognitionRequestBudget.Expired.class,
                () -> archive.save(report(), CognitionRequestBudget.start(budget))));
        Thread caller = Thread.ofVirtual().start(call);
        try {
            assertTrue(gate.entered.await(5, TimeUnit.SECONDS));
            if (shutdown) archive.close();
            assertEquals("cognition_deadline_exceeded", call.get(5, TimeUnit.SECONDS).getMessage());
        } finally {
            archive.close();
            gate.resume.countDown();
            assertTrue(caller.join(Duration.ofSeconds(5)));
        }
        assertTrue(gate.worker.get().join(Duration.ofSeconds(5)));
        assertEquals(0, requests.get());
    }

    @Test
    void lostConfirmationAndProxyRejectionRemainUnknownWithoutAnotherPost() throws Exception {
        var requests = new AtomicInteger();
        var received = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                if (requests.incrementAndGet() == 1) {
                    received.countDown();
                    try {
                        release.await(6, TimeUnit.SECONDS);
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                    }
                } else {
                    exchange.sendResponseHeaders(503, -1);
                }
            }
        });
        server.start();

        try {
            assertThrows(ArchiveOutcomeUnknown.class,
                    () -> archive.save(report(), CognitionRequestBudget.start(Duration.ofSeconds(2))));
            assertEquals(0, received.getCount());
            assertEquals(1, requests.get());
        } finally {
            release.countDown();
        }
        assertThrows(ArchiveOutcomeUnknown.class,
                () -> archive.save(report(), CognitionRequestBudget.start(Duration.ofSeconds(5))));
        assertEquals(2, requests.get());
    }

    @Test
    void aClickHouseErrorDoesNotEstablishTheArchiveOutcome() {
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                byte[] body = "Code: 469. DB::Exception: synthetic constraint rejection".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("X-ClickHouse-Exception-Code", "469");
                exchange.sendResponseHeaders(500, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();

        var failure = assertThrows(ArchiveOutcomeUnknown.class,
                () -> archive.save(report(), CognitionRequestBudget.start(Duration.ofSeconds(5))));
        assertEquals("report_archive_outcome_unknown", failure.getMessage());
        assertNull(failure.getCause());
    }

    @ParameterizedTest
    @ValueSource(strings = {"bare", "wrong_query", "missing_summary", "no_rows", "two_rows", "body"})
    void anUncorrelatedOrIncompleteHttpSuccessIsUnknown(String response) {
        var requests = new AtomicInteger();
        server.createContext("/", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                var queryId = switch (response) {
                    case "bare" -> null;
                    case "wrong_query" -> "another-query";
                    default -> "report-fixture";
                };
                var rows = switch (response) {
                    case "bare", "missing_summary" -> null;
                    case "no_rows" -> "0";
                    case "two_rows" -> "2";
                    default -> "1";
                };
                respond(exchange, queryId, rows, response.equals("body") ? "incomplete reply" : "");
            }
        });
        server.start();

        assertThrows(ArchiveOutcomeUnknown.class,
                () -> archive.save(report(), CognitionRequestBudget.start(Duration.ofSeconds(5))));
        assertEquals(1, requests.get());
    }

    @Test
    void invalidConnectionConfigurationIsDeferredUntilAnArchiveIsRequested() {
        try (var invalid = new ClickHouseReportArchive("invalid", "fixture_writer", "synthetic", mapper)) {
            assertThrows(IllegalArgumentException.class,
                    () -> invalid.save(report(), CognitionRequestBudget.start(Duration.ofSeconds(5))));
        }
    }

    @Test
    void shutdownReleasesWaitingCallerWithUnknownOutcome() throws Exception {
        var received = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                received.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        server.start();
        var call = new FutureTask<>(() -> assertThrows(ArchiveOutcomeUnknown.class,
                () -> archive.save(report(), CognitionRequestBudget.start(Duration.ofSeconds(15)))));
        Thread caller = Thread.ofVirtual().start(call);
        try {
            assertTrue(received.await(5, TimeUnit.SECONDS));
            archive.close();
            assertEquals("report_archive_outcome_unknown", call.get(3, TimeUnit.SECONDS).getMessage());
        } finally {
            release.countDown();
            assertTrue(caller.join(Duration.ofSeconds(5)));
        }
    }

    private static void respond(HttpExchange exchange, String queryId, String rows, String body) throws IOException {
        if (queryId != null) exchange.getResponseHeaders().set("X-ClickHouse-Query-Id", queryId);
        if (rows != null) exchange.getResponseHeaders().set("X-ClickHouse-Summary", "{\"written_rows\":\"" + rows + "\"}");
        byte[] content = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, content.length);
        exchange.getResponseBody().write(content);
    }

    private static NarrativeReportResult report() {
        var end = LocalDateTime.parse("2026-12-04T09:00:00.123");
        return NarrativeReportResult.builder().reportId("report-fixture").reader(new CaseReader(3, 7, true))
                .reportType(NarrativeReportType.DAILY).windowStart(end.minusDays(1)).windowEnd(end)
                .generatedAt(end.plusSeconds(2)).alertCount(2).truncated(true)
                .aggregationMode(NarrativeReportResult.AggregationMode.SIDECAR)
                .title("每日研判").content("正文\n\"引号\"与反斜线\\").summary("合成摘要")
                .severityDistributionJson("{\"HIGH\":2}").build();
    }

    private record Request(String database, String authorization, String query, String body) { }

    private static final class Preparation {
        private final AtomicReference<Thread> worker = new AtomicReference<>();
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch resume = new CountDownLatch(1);
    }

    public static final class GatedSocketFactory implements ClickHouseSocketFactory {
        private static final AtomicReference<Preparation> gate = new AtomicReference<>();

        @Override
        public boolean supports(Class<?> type) {
            return type == PlainConnectionSocketFactory.class;
        }

        @Override
        public <T> T create(ClickHouseConfig config, Class<T> type) throws IOException {
            var preparation = gate.get();
            preparation.worker.set(Thread.currentThread());
            preparation.entered.countDown();
            try {
                if (!preparation.resume.await(6, TimeUnit.SECONDS)) throw new IOException("socket factory fixture not released");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException(interrupted);
            }
            return type.cast(PlainConnectionSocketFactory.getSocketFactory());
        }
    }
}
