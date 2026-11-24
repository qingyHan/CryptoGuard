package com.crypto.api.cognition.outbound;

import com.crypto.cognition.evidence.model.DataProvenance;
import com.crypto.cognition.evidence.model.EvidenceNode;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.model.NodeType;
import com.crypto.cognition.why.WhyEngineService;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Java → Python 侧车的线上格式契约（N-02）。
 *
 * <p>Java 端以 {@code LocalDateTime} 表示 UTC 时刻，侧车的 Pydantic 模型要求时间带时区。
 * 本测试把真实发出的请求体与 {@code crypto-cognition-py/tests/fixtures/java_why_request.json}
 * 逐字段比较；侧车的 {@code test_java_wire_contract.py} 用同一份样例校验 {@code WhyRequest}。
 * 任一端改动格式都会让其中一个测试失败。</p>
 */
class CognitionSidecarWireContractTest {

    private static final Path FIXTURE =
            Path.of("..", "crypto-cognition-py", "tests", "fixtures", "java_why_request.json");

    /** 与 Spring Boot 默认配置一致：注册 JSR-310、日期不写成时间戳、忽略 null（application.yml）。 */
    private static ObjectMapper springLikeObjectMapper() {
        return new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .setSerializationInclusion(JsonInclude.Include.NON_NULL);
    }

    @Test
    void whyRequestIsSentWithUtcOffsetMatchingTheSidecarFixture() throws Exception {
        AtomicReference<String> body = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/cognition/why/analyze", exchange -> {
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] payload = "{\"summary\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        server.start();
        try {
            CognitionPyClient client = new CognitionPyClient(
                    springLikeObjectMapper(),
                    "http://127.0.0.1:" + server.getAddress().getPort(),
                    true,
                    5_000,
                    "token",
                    new SimpleMeterRegistry());

            WhyEngineService.WhyRequestDto request = WhyEngineService.WhyRequestDto.builder()
                    .trigger(MarketEvent.builder()
                            .eventId("alert-1792479428032-ecad7f01")
                            .eventType("VOLUME_ANOMALY")
                            .severity("MEDIUM")
                            .symbol("BNB-USDT")
                            .triggerTime(LocalDateTime.of(2026, 11, 2, 8, 11, 12, 931_000_000))
                            .message("[BNB 交易量异常检测] BNB-USDT最近1分钟成交量为基准均值的3.07倍 (阈值: 3.00倍)")
                            .payloadJson("{}")
                            .provenance(DataProvenance.DERIVED)
                            .build())
                    .rankedNodes(List.of(EvidenceNode.builder()
                            .graphId("graph-alert-1792479428032-ecad7f01")
                            .nodeId("trigger-alert-1792479428032-ecad7f01")
                            .nodeType(NodeType.MARKET_EVENT)
                            .payload("{}")
                            .relevanceScore(1.0f)
                            .provenance(DataProvenance.DERIVED)
                            .createdAt(LocalDateTime.of(2026, 11, 2, 8, 11, 13))
                            .build()))
                    .collectionStatus(Map.of("KLINE_SNAPSHOT", "RETURNED"))
                    .correlationId("why-alert-1792479428032-ecad7f01")
                    .build();

            client.post("/api/cognition/why/analyze", request, JsonNode.class);

            ObjectMapper reader = new ObjectMapper();
            JsonNode expected = reader.readTree(Files.readString(FIXTURE, StandardCharsets.UTF_8));
            assertEquals(expected, reader.readTree(body.get()));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void localDateTimeWithoutFractionIsStillSentAsUtcInstant() throws Exception {
        CognitionPyClient client = new CognitionPyClient(
                springLikeObjectMapper(), "http://127.0.0.1:1", false, 1_000, "", new SimpleMeterRegistry());

        String json = client.wireObjectMapper()
                .writeValueAsString(Map.of("t", LocalDateTime.of(2026, 1, 1, 0, 0)));

        assertEquals("{\"t\":\"2026-01-01T00:00:00Z\"}", json);
    }
}
