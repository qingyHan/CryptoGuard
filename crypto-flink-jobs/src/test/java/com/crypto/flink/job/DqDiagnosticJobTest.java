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

import java.math.BigDecimal;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link DqDiagnosticJob} 的单元测试类，针对累加器、聚合器和规则归因自愈逻辑进行多维度验证。
 *
 */
class DqDiagnosticJobTest {

    private DqMetricsAggregator aggregator;
    private DqDiagnoseAsyncFunction asyncFunction;
    private Method ruleDiagnosticsMethod;

    @BeforeEach
    void setUp() throws Exception {
        aggregator = new DqMetricsAggregator();
        // 初始化异步方法实例并利用反射获取私有的 executeRuleBasedDiagnostics 方法
        asyncFunction = new DqDiagnoseAsyncFunction(
                "http://dummy-url:8080/api/internal/dq/diagnose", "test-token");
        ruleDiagnosticsMethod = DqDiagnoseAsyncFunction.class.getDeclaredMethod("executeRuleBasedDiagnostics", DqAggregateResult.class);
        ruleDiagnosticsMethod.setAccessible(true);
    }

    @Test
    void internalDiagnosisRequestShouldSendServiceTokenAndConsumeHttp200() throws Exception {
        AtomicReference<String> token = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/api/internal/dq/diagnose", exchange -> {
            token.set(exchange.getRequestHeaders().getFirst("X-Internal-Token"));
            body.set(new String(exchange.getRequestBody().readAllBytes()));
            byte[] response = ("{\"code\":200,\"data\":{"
                    + "\"cause\":\"clock_skew\",\"confidence\":0.91,"
                    + "\"suggestedAction\":\"throttle\",\"reason\":\"clock\"}}")
                    .getBytes();
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();

        try {
            DqDiagnoseAsyncFunction function = new DqDiagnoseAsyncFunction(
                    "http://127.0.0.1:" + server.getAddress().getPort()
                            + "/api/internal/dq/diagnose",
                    "service-token");
            function.open(new OpenContext() { });
            DqAggregateResult input = DqAggregateResult.builder()
                    .symbol("BTC-USDT")
                    .source("OKX")
                    .windowEnd(1_710_000_000_000L)
                    .totalCount(1)
                    .clockSkewCount(1)
                    .reasonCodes(List.of("CLOCK_SKEW"))
                    .build();
            CompletableFuture<Collection<DqDiagnosisRecord>> completed = new CompletableFuture<>();
            function.asyncInvoke(input, new ResultFuture<>() {
                @Override
                public void complete(Collection<DqDiagnosisRecord> result) {
                    completed.complete(result);
                }

                @Override
                public void completeExceptionally(Throwable error) {
                    completed.completeExceptionally(error);
                }
            });

            DqDiagnosisRecord record = completed.get(5, TimeUnit.SECONDS).iterator().next();
            assertEquals("service-token", token.get());
            assertTrue(body.get().contains("\"symbol\":\"BTC-USDT\""));
            assertEquals("clock_skew", record.getCause());
            assertEquals("throttle", record.getSuggestedAction());
            assertEquals(0.91f, record.getConfidence(), 0.0001f);
        } finally {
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

    private DqDiagnosisRecord invokeRuleBasedDiagnostics(DqAggregateResult result) throws Exception {
        return (DqDiagnosisRecord) ruleDiagnosticsMethod.invoke(asyncFunction, result);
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
    void invalidProducerPayloadShouldProduceQuarantineDiagnosis() throws Exception {
        DqAggregateResult result = DqAggregateResult.builder()
                .symbol("BTC-USDT")
                .source("OKX")
                .windowEnd(1_710_000_000_000L)
                .totalCount(3)
                .invalidPayloadCount(3)
                .reasonCodes(List.of("INVALID_PRICE"))
                .build();

        DqDiagnosisRecord record = invokeRuleBasedDiagnostics(result);

        assertEquals("invalid_payload", record.getCause());
        assertEquals("quarantine", record.getSuggestedAction());
        assertEquals(0.95f, record.getConfidence());
    }

    @Test
    void lowDqScoreShouldProduceQuarantineDiagnosis() throws Exception {
        DqAggregateResult result = DqAggregateResult.builder()
                .symbol("BTC-USDT")
                .source("OKX")
                .windowEnd(1_710_000_000_000L)
                .totalCount(2)
                .lowDqScoreCount(2)
                .reasonCodes(List.of("LOW_DQ_SCORE"))
                .build();

        DqDiagnosisRecord record = invokeRuleBasedDiagnostics(result);

        assertEquals("low_dq_score", record.getCause());
        assertEquals("quarantine", record.getSuggestedAction());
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

    @Test
    void testRuleBasedDiagnostics_时钟偏置主导() throws Exception {
        DqAggregateResult result = DqAggregateResult.builder()
                .symbol("BTC-USDT")
                .source("binance")
                .windowEnd(1600000000000L)
                .clockSkewCount(5)
                .latencySpikeCount(2)
                .seqGapCount(1)
                .reasonCodes(Arrays.asList("clock_skew", "latency_spike"))
                .build();

        DqDiagnosisRecord record = invokeRuleBasedDiagnostics(result);

        assertNotNull(record);
        assertEquals(1600000000000L, record.getEventTime());
        assertEquals("BTC-USDT", record.getSymbol());
        assertEquals("binance", record.getSource());
        assertEquals("clock_skew", record.getCause());
        assertEquals(0.90f, record.getConfidence(), 0.0001f);
        assertEquals("throttle", record.getSuggestedAction());
        assertFalse(record.isAutoExecuted());
    }

    @Test
    void testRuleBasedDiagnostics_延迟突刺主导() throws Exception {
        DqAggregateResult result = DqAggregateResult.builder()
                .symbol("ETH-USDT")
                .source("okx")
                .windowEnd(1600000000000L)
                .clockSkewCount(2)
                .latencySpikeCount(6)
                .seqGapCount(3)
                .reasonCodes(Arrays.asList("latency_spike", "seq_gap"))
                .build();

        DqDiagnosisRecord record = invokeRuleBasedDiagnostics(result);

        assertNotNull(record);
        assertEquals("latency_spike", record.getCause());
        assertEquals(0.85f, record.getConfidence(), 0.0001f);
        assertEquals("warn", record.getSuggestedAction());
    }

    @Test
    void testRuleBasedDiagnostics_序列断裂主导() throws Exception {
        DqAggregateResult result = DqAggregateResult.builder()
                .symbol("BTC-USDT")
                .source("bybit")
                .windowEnd(1600000000000L)
                .clockSkewCount(1)
                .latencySpikeCount(1)
                .seqGapCount(4)
                .reasonCodes(Arrays.asList("seq_gap"))
                .build();

        DqDiagnosisRecord record = invokeRuleBasedDiagnostics(result);

        assertNotNull(record);
        assertEquals("seq_gap", record.getCause());
        assertEquals(0.80f, record.getConfidence(), 0.0001f);
        assertEquals("quarantine", record.getSuggestedAction());
    }

    @Test
    void testRuleBasedDiagnostics_无异常降级为未知() throws Exception {
        DqAggregateResult result = DqAggregateResult.builder()
                .symbol("BTC-USDT")
                .source("binance")
                .windowEnd(1600000000000L)
                .clockSkewCount(0)
                .latencySpikeCount(0)
                .seqGapCount(0)
                .build();

        DqDiagnosisRecord record = invokeRuleBasedDiagnostics(result);

        assertNotNull(record);
        assertEquals("unknown", record.getCause());
        assertEquals(0.50f, record.getConfidence(), 0.0001f);
        assertEquals("ignore", record.getSuggestedAction());
    }

    @Test
    void testRuleBasedDiagnostics_等量并列处理() throws Exception {
        // 当 skew 与 latency 等量并列，且大于 gap 时，skew 应该胜出
        DqAggregateResult result = DqAggregateResult.builder()
                .symbol("BTC-USDT")
                .source("binance")
                .windowEnd(1600000000000L)
                .clockSkewCount(3)
                .latencySpikeCount(3)
                .seqGapCount(0)
                .build();

        DqDiagnosisRecord record = invokeRuleBasedDiagnostics(result);

        assertNotNull(record);
        assertEquals("clock_skew", record.getCause());
        assertEquals(0.90f, record.getConfidence(), 0.0001f);
        assertEquals("throttle", record.getSuggestedAction());
    }
}
