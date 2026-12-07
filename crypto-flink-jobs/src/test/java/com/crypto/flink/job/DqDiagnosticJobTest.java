package com.crypto.flink.job;

import com.crypto.common.entity.DqRejectedTradeEvent;
import com.crypto.flink.model.DqAggregateResult;
import com.crypto.flink.model.DqDiagnosisRecord;
import com.crypto.flink.job.DqDiagnosticJob.DqAggregateAccumulator;
import com.crypto.flink.job.DqDiagnosticJob.DqMetricsAggregator;
import com.crypto.flink.job.DqDiagnosticJob.DqDiagnoseAsyncFunction;
import com.sun.net.httpserver.HttpServer;
import org.apache.flink.api.common.functions.OpenContext;
import org.apache.flink.streaming.api.functions.async.ResultFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.Arguments;
import java.util.stream.Stream;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link DqDiagnosticJob} 的单元测试类，验证聚合事实、内部 HTTP 契约和失败表达；诊断规则测试位于 Python 所有者。
 *
 */
class DqDiagnosticJobTest {

    private DqMetricsAggregator aggregator;

    @BeforeEach
    void setUp() {
        aggregator = new DqMetricsAggregator();
    }

    private static DqAggregateResult request() {
        return DqAggregateResult.builder().symbol("BTC-USDT").source("OKX").windowEnd(1_710_000_000_000L)
                .totalCount(1).clockSkewCount(1).reasonCodes(List.of("CLOCK_SKEW")).build();
    }

    private static ResultFuture<DqDiagnosisRecord> result(CompletableFuture<Collection<DqDiagnosisRecord>> completed) {
        return new ResultFuture<>() {
            @Override public void complete(Collection<DqDiagnosisRecord> records) { completed.complete(records); }
            @Override public void completeExceptionally(Throwable error) { completed.completeExceptionally(error); }
        };
    }

    @Test
    void internalDiagnosisRequestShouldSendServiceTokenAndConsumeRawDto() throws Exception {
        AtomicReference<String> token = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        String reply = """
                {"cause":"clock_skew","confidence":0.91,"suggestedAction":"throttle",
                 "reason":"clock","executionPath":"SIDECAR"}
                """;
        DqDiagnosisRecord record = invokeHttp(200, reply, token, body);
        assertEquals("service-token", token.get());
        assertTrue(body.get().contains("\"symbol\":\"BTC-USDT\""));
        assertEquals("clock_skew", record.getCause());
        assertEquals("throttle", record.getSuggestedAction());
        assertEquals(0.91f, record.getConfidence(), 0.0001f);
        assertEquals(DqDiagnosisRecord.ExecutionPath.SIDECAR, record.getExecutionPath());
        assertFalse(record.isAutoExecuted());
    }

    @Test
    void pythonDeterministicResultIsPreservedInsteadOfRecomputed() throws Exception {
        var record = invokeHttp(200, """
                {"cause":"unknown","confidence":0,"suggestedAction":"ignore","reason":"no evidence",
                 "executionPath":"DETERMINISTIC_FALLBACK","degradedReason":"LlmUnavailableError"}
                """, new AtomicReference<>(), new AtomicReference<>());
        assertEquals("unknown", record.getCause());
        assertEquals(0.0f, record.getConfidence());
        assertEquals("ignore", record.getSuggestedAction());
        assertEquals(DqDiagnosisRecord.ExecutionPath.DETERMINISTIC_FALLBACK, record.getExecutionPath());
        assertEquals("LlmUnavailableError", record.getDegradedReason());
    }

    static Stream<Arguments> unavailableResponses() {
        return Stream.of(
                Arguments.of(503, "unavailable", DqDiagnosisRecord.FailureReason.HTTP_ERROR),
                Arguments.of(200, "not-json", DqDiagnosisRecord.FailureReason.INVALID_RESPONSE),
                Arguments.of(200, "{\"code\":200,\"data\":{}}", DqDiagnosisRecord.FailureReason.INVALID_RESPONSE),
                Arguments.of(200, "{\"cause\":\"clock_skew\",\"suggestedAction\":\"throttle\",\"reason\":\"clock\",\"executionPath\":\"SIDECAR\"}", DqDiagnosisRecord.FailureReason.INVALID_RESPONSE),
                Arguments.of(200, "{\"cause\":\"clock_skew\",\"confidence\":2,\"suggestedAction\":\"throttle\",\"reason\":\"clock\",\"executionPath\":\"SIDECAR\"}", DqDiagnosisRecord.FailureReason.INVALID_RESPONSE),
                Arguments.of(200, null, DqDiagnosisRecord.FailureReason.TRANSPORT_FAILURE));
    }

    @ParameterizedTest
    @MethodSource("unavailableResponses")
    void failedDiagnosisCannotProduceCauseConfidenceOrAction(int status, String response,
            DqDiagnosisRecord.FailureReason reason) throws Exception {
        assertUnavailable(invokeHttp(status, response, new AtomicReference<>(), new AtomicReference<>()), reason);
    }

    @Test
    void operatorTimeoutIsRecordedWithoutRestartingTheJobOrInventingDiagnosis() {
        var function = new DqDiagnoseAsyncFunction("http://127.0.0.1:8080/api/internal/dq/diagnose", "synthetic-token");
        CompletableFuture<Collection<DqDiagnosisRecord>> completed = new CompletableFuture<>();
        function.timeout(request(), result(completed));
        assertUnavailable(completed.join().iterator().next(), DqDiagnosisRecord.FailureReason.TIMEOUT);
    }

    private static void assertUnavailable(DqDiagnosisRecord record, DqDiagnosisRecord.FailureReason reason) {
        assertEquals(DqDiagnosisRecord.ExecutionPath.FAILED, record.getExecutionPath());
        assertEquals(reason.name(), record.getDegradedReason());
        assertNull(record.getCause());
        assertNull(record.getConfidence());
        assertNull(record.getSuggestedAction());
        assertFalse(record.isAutoExecuted());
        assertEquals(List.of("CLOCK_SKEW"), record.getEvidenceRefs());
    }

    private static DqDiagnosisRecord invokeHttp(int status, String reply, AtomicReference<String> token,
            AtomicReference<String> body) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/internal/dq/diagnose", exchange -> {
            token.set(exchange.getRequestHeaders().getFirst("X-Internal-Token"));
            body.set(new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            if (reply != null) {
                byte[] response = reply.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status, response.length);
                exchange.getResponseBody().write(response);
            }
            exchange.close();
        });
        server.start();
        var function = new DqDiagnoseAsyncFunction("http://127.0.0.1:" + server.getAddress().getPort()
                + "/api/internal/dq/diagnose", "service-token");
        try {
            function.open(new OpenContext() {});
            CompletableFuture<Collection<DqDiagnosisRecord>> completed = new CompletableFuture<>();
            function.asyncInvoke(request(), result(completed));
            return completed.get(5, TimeUnit.SECONDS).iterator().next();
        } finally {
            function.close();
            server.stop(0);
        }
    }

    @Test
    void diagnosisClientShouldRejectPublicEndpointOrMissingServiceToken() {
        assertThrows(IllegalArgumentException.class, () -> new DqDiagnoseAsyncFunction(
                "http://crypto-api:8080/api/cognition/diagnose", "service-token"));
        assertThrows(IllegalArgumentException.class, () -> new DqDiagnoseAsyncFunction(
                "http://crypto-api:8080/api/internal/dq/diagnose", ""));
    }

    @Test
    void testCreateAccumulator_初始化状态验证() {
        DqAggregateAccumulator accum = aggregator.createAccumulator();
        assertNotNull(accum);
        assertNull(accum.symbol);
        assertNull(accum.source);
        assertEquals(0, accum.totalCount);
        assertEquals(0, accum.clockSkewCount);
        assertEquals(0, accum.latencySpikeCount);
        assertEquals(0, accum.seqGapCount);
        assertEquals(0, accum.lowDqScoreCount);
        assertEquals(0, accum.invalidPayloadCount);
        assertEquals(0, accum.unknownReasonCount);
        assertEquals(0.0, accum.sumDqScore, 0.0001);
        assertTrue(accum.reasonCodes.isEmpty());
        assertTrue(accum.reasonDetails.isEmpty());
    }

    @Test
    void testAdd_单条时钟偏置事件累加() {
        DqAggregateAccumulator accum = aggregator.createAccumulator();
        DqRejectedTradeEvent event = DqRejectedTradeEvent.builder()
                .stdSymbol("BTC-USDT")
                .sourceExchange("binance")
                .dqScore(new BigDecimal("0.85"))
                .reasonCode("clock_skew")
                .reasonDetail("System time is 6000ms ahead")
                .build();

        accum = aggregator.add(event, accum);

        assertEquals("BTC-USDT", accum.symbol);
        assertEquals("binance", accum.source);
        assertEquals(1, accum.totalCount);
        assertEquals(1, accum.clockSkewCount);
        assertEquals(0, accum.latencySpikeCount);
        assertEquals(0, accum.seqGapCount);
        assertEquals(0.85, accum.sumDqScore, 0.0001);
        assertTrue(accum.reasonCodes.contains("clock_skew"));
        assertTrue(accum.reasonDetails.contains("System time is 6000ms ahead"));
    }

    @Test
    void testAdd_多条混合异常事件聚合() {
        DqAggregateAccumulator accum = aggregator.createAccumulator();
        DqRejectedTradeEvent e1 = DqRejectedTradeEvent.builder()
                .stdSymbol("BTC-USDT")
                .sourceExchange("binance")
                .dqScore(new BigDecimal("0.50"))
                .reasonCode("clock_skew")
                .reasonDetail("Clock skew")
                .build();

        DqRejectedTradeEvent e2 = DqRejectedTradeEvent.builder()
                .stdSymbol("BTC-USDT")
                .sourceExchange("binance")
                .dqScore(new BigDecimal("0.60"))
                .reasonCode("latency_spike")
                .reasonDetail("Latency spike")
                .build();

        DqRejectedTradeEvent e3 = DqRejectedTradeEvent.builder()
                .stdSymbol("BTC-USDT")
                .sourceExchange("binance")
                .dqScore(new BigDecimal("0.70"))
                .reasonCode("seq_gap")
                .reasonDetail("Seq gap")
                .build();

        accum = aggregator.add(e1, accum);
        accum = aggregator.add(e2, accum);
        accum = aggregator.add(e3, accum);

        assertEquals(3, accum.totalCount);
        assertEquals(1, accum.clockSkewCount);
        assertEquals(1, accum.latencySpikeCount);
        assertEquals(1, accum.seqGapCount);
        assertEquals(1.80, accum.sumDqScore, 0.0001);
        assertEquals(3, accum.reasonCodes.size());
        assertTrue(accum.reasonCodes.containsAll(Arrays.asList("clock_skew", "latency_spike", "seq_gap")));
    }

    @Test
    void producerReasonCodesShouldMapToDiagnosticCategories() {
        DqAggregateAccumulator accum = aggregator.createAccumulator();
        DqRejectedTradeEvent lowScore = DqRejectedTradeEvent.builder()
                .stdSymbol("BTC-USDT")
                .sourceExchange("OKX")
                .reasonCode("LOW_DQ_SCORE")
                .dqScore(new BigDecimal("0.40"))
                .build();
        DqRejectedTradeEvent invalidPrice = DqRejectedTradeEvent.builder()
                .stdSymbol("BTC-USDT")
                .sourceExchange("OKX")
                .reasonCode("INVALID_PRICE")
                .dqScore(BigDecimal.ZERO)
                .build();

        aggregator.add(lowScore, accum);
        aggregator.add(invalidPrice, accum);

        DqAggregateResult result = aggregator.getResult(accum);
        assertEquals(1, result.getLowDqScoreCount());
        assertEquals(1, result.getInvalidPayloadCount());
        assertEquals(0, result.getUnknownReasonCount());
    }

    @Test
    void unknownReasonCodeShouldBeCountedExplicitly() {
        DqAggregateAccumulator accum = aggregator.createAccumulator();
        aggregator.add(DqRejectedTradeEvent.builder()
                .stdSymbol("BTC-USDT")
                .sourceExchange("OKX")
                .reasonCode("SOMETHING_NEW")
                .build(), accum);

        assertEquals(1, aggregator.getResult(accum).getUnknownReasonCount());
    }



    @Test
    void testGetResult_平均DQ分计算验证() {
        DqAggregateAccumulator accum = aggregator.createAccumulator();
        accum.symbol = "ETH-USDT";
        accum.source = "okx";
        accum.totalCount = 4;
        accum.sumDqScore = 3.2;
        accum.clockSkewCount = 2;
        accum.reasonCodes.add("clock_skew");

        DqAggregateResult result = aggregator.getResult(accum);

        assertNotNull(result);
        assertEquals("ETH-USDT", result.getSymbol());
        assertEquals("okx", result.getSource());
        assertEquals(4, result.getTotalCount());
        assertEquals(0.8, result.getAvgDqScore(), 0.0001);
        assertEquals(2, result.getClockSkewCount());
        assertTrue(result.getReasonCodes().contains("clock_skew"));
    }

    @Test
    void testGetResult_空累加器防御() {
        DqAggregateAccumulator accum = aggregator.createAccumulator();
        DqAggregateResult result = aggregator.getResult(accum);

        assertNotNull(result);
        assertEquals(0, result.getTotalCount());
        assertEquals(1.0, result.getAvgDqScore(), 0.0001);
    }

    @Test
    void testMerge_双累加器合并() {
        DqAggregateAccumulator a = aggregator.createAccumulator();
        a.symbol = "BTC-USDT";
        a.source = "binance";
        a.totalCount = 2;
        a.sumDqScore = 1.6;
        a.clockSkewCount = 1;
        a.reasonCodes.add("clock_skew");
        a.reasonDetails.add("Skew detail");

        DqAggregateAccumulator b = aggregator.createAccumulator();
        b.symbol = "BTC-USDT";
        b.source = "binance";
        b.totalCount = 3;
        b.sumDqScore = 2.4;
        b.latencySpikeCount = 2;
        b.reasonCodes.add("latency_spike");
        b.reasonDetails.add("Latency detail");

        DqAggregateAccumulator merged = aggregator.merge(a, b);

        assertEquals(5, merged.totalCount);
        assertEquals(1, merged.clockSkewCount);
        assertEquals(2, merged.latencySpikeCount);
        assertEquals(4.0, merged.sumDqScore, 0.0001);
        assertEquals(2, merged.reasonCodes.size());
        assertTrue(merged.reasonCodes.containsAll(Arrays.asList("clock_skew", "latency_spike")));
        assertEquals(2, merged.reasonDetails.size());
    }

    @Test
    void testMerge_空累加器合并() {
        DqAggregateAccumulator a = aggregator.createAccumulator();
        a.symbol = "BTC-USDT";
        a.source = "binance";
        a.totalCount = 1;
        a.sumDqScore = 0.9;

        DqAggregateAccumulator b = aggregator.createAccumulator();

        DqAggregateAccumulator merged1 = aggregator.merge(a, b);
        assertEquals(1, merged1.totalCount);
        assertEquals(0.9, merged1.sumDqScore, 0.0001);

        DqAggregateAccumulator merged2 = aggregator.merge(b, a);
        assertEquals(1, merged2.totalCount);
        assertEquals(0.9, merged2.sumDqScore, 0.0001);
    }
}
