package com.crypto.api.service;

import com.crypto.api.config.NotificationProperties;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AlertNotificationChannelClientTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Test
    void cepNotificationsPreserveExactRuleEvidenceWithoutUnrelatedMetadata() throws Exception {
        var client = new AlertNotificationChannelClient(new NotificationProperties(), new RestTemplateBuilder());
        var fact = com.crypto.common.cep.CepConditionEvidence.matched(0, "rise", 300_000,
                new com.crypto.common.cep.CepRuleDefinition.Condition(
                        com.crypto.common.cep.CepRuleDefinition.ConditionType.PRICE_SPIKE,
                        com.crypto.common.cep.CepRuleDefinition.Operator.GREATER_THAN,
                        new java.math.BigDecimal("1.000000000000000001"), 5),
                new com.crypto.common.cep.CepMetricObservation(
                        com.crypto.common.cep.CepMetricObservation.Status.AVAILABLE,
                        new java.math.BigDecimal("200"), new java.math.BigDecimal("100"), 0, 300_000));
        var alert = AlertRecord.builder().alertType(AlertType.CEP_RULE_MATCH).symbol("BTC-USDT")
                .message("规则命中").metadata(Map.of("schemaVersion", 2, "ruleId", "cep-window",
                        "matchedConditions", java.util.List.of(fact), "matchSummary", fact.description(),
                        "unrelated", "not forwarded")).build();
        var payload = client.preparePayload(AlertNotificationRoutingService.CHANNEL_WEBHOOK, alert, "operator");
        var json = OBJECT_MAPPER.readTree(OBJECT_MAPPER.writeValueAsString(payload.get("ruleEvidence")));
        assertEquals("CEP_RULE_MATCH", payload.get("alertType"));
        assertEquals("1.000000000000000001", json.path("matchedConditions").get(0).path("threshold").asText());
        assertEquals("200", json.path("matchedConditions").get(0).path("numerator").asText());
        assertFalse(json.has("unrelated"));
        assertTrue(client.preparePayload(AlertNotificationRoutingService.CHANNEL_TELEGRAM, alert, "operator")
                .get("text").toString().endsWith(fact.description()));
    }

    @Test
    void telegramShouldUseNativeBotApiContractWithoutBearerHeader() throws Exception {
        AtomicReference<String> requestPath = new AtomicReference<>();
        AtomicReference<String> authorization = new AtomicReference<>();
        AtomicReference<String> idempotencyKey = new AtomicReference<>();
        AtomicReference<Map<String, Object>> requestBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> captureRequest(
                exchange, requestPath, authorization, idempotencyKey, requestBody));
        server.start();

        try {
            NotificationProperties properties = new NotificationProperties();
            properties.getTelegram().setEnabled(true);
            properties.getTelegram().setApiBaseUrl(
                    "http://127.0.0.1:" + server.getAddress().getPort());
            properties.getTelegram().setBotToken("test-bot-token");
            properties.getTelegram().setChatId("-100123456");
            AlertNotificationChannelClient client = new AlertNotificationChannelClient(
                    properties, new RestTemplateBuilder());

            AlertRecord alert = AlertRecord.builder()
                            .alertId("alert-001")
                            .symbol("BTC-USDT")
                            .severity(AlertSeverity.CRITICAL)
                            .alertType(AlertType.PRICE_SPIKE)
                            .message("价格快速上涨")
                            .build();
            AlertNotificationChannelClient.DeliveryAttempt attempt = client.sendPayload(
                    AlertNotificationRoutingService.CHANNEL_TELEGRAM,
                    client.preparePayload(AlertNotificationRoutingService.CHANNEL_TELEGRAM, alert, "operator"),
                    "alert-001");

            assertEquals(AlertNotificationRoutingService.STATUS_DELIVERED, attempt.status());
            assertEquals("/bottest-bot-token/sendMessage", requestPath.get());
            assertEquals(null, authorization.get());
            assertEquals("alert-001", idempotencyKey.get());
            assertEquals("-100123456", requestBody.get().get("chat_id"));
            assertTrue(String.valueOf(requestBody.get().get("text")).contains("BTC-USDT"));
            assertEquals(true, requestBody.get().get("disable_web_page_preview"));
            assertFalse(requestBody.get().containsKey("channel"));
            assertFalse(requestBody.get().containsKey("parseMode"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void emailDigestShouldForwardStableIdempotencyKeyAndOriginalPayload() throws Exception {
        AtomicReference<String> requestPath = new AtomicReference<>();
        AtomicReference<String> authorization = new AtomicReference<>();
        AtomicReference<String> idempotencyKey = new AtomicReference<>();
        AtomicReference<Map<String, Object>> requestBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> captureRequest(
                exchange, requestPath, authorization, idempotencyKey, requestBody));
        server.start();

        try {
            NotificationProperties properties = new NotificationProperties();
            properties.getEmail().setEnabled(true);
            properties.getEmail().setUrl(
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/digest");
            properties.getEmail().setSecret("email-provider-secret");
            AlertNotificationChannelClient client = new AlertNotificationChannelClient(
                    properties, new RestTemplateBuilder());
            Map<String, Object> payload = Map.of(
                    "type", "ALERT_DIGEST",
                    "alertCount", 3,
                    "idempotencyKey", "alert-digest:2026-07-29");

            AlertNotificationChannelClient.DeliveryAttempt attempt = client.sendPayload(
                    AlertNotificationRoutingService.CHANNEL_EMAIL,
                    payload,
                    "alert-digest:2026-07-29");

            assertEquals(AlertNotificationRoutingService.STATUS_DELIVERED, attempt.status());
            assertEquals("/digest", requestPath.get());
            assertEquals("Bearer email-provider-secret", authorization.get());
            assertEquals("alert-digest:2026-07-29", idempotencyKey.get());
            assertEquals("ALERT_DIGEST", requestBody.get().get("type"));
            assertEquals(3, requestBody.get().get("alertCount"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void telegramShouldRemainPendingUntilTokenAndChatIdAreBothConfigured() {
        NotificationProperties properties = new NotificationProperties();
        properties.getTelegram().setEnabled(true);
        properties.getTelegram().setBotToken("configured-token");
        AlertNotificationChannelClient client = new AlertNotificationChannelClient(
                properties, new RestTemplateBuilder());

        assertFalse(client.isConfigured(AlertNotificationRoutingService.CHANNEL_TELEGRAM));
        assertEquals(
                "PENDING_CONFIGURATION",
                client.configuredStatus(AlertNotificationRoutingService.CHANNEL_TELEGRAM));
    }

    @Test
    void telegramHttpFailureShouldPreserveStatusForRetryAudit() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(429, -1);
            exchange.close();
        });
        server.start();

        try {
            NotificationProperties properties = new NotificationProperties();
            properties.getTelegram().setEnabled(true);
            properties.getTelegram().setApiBaseUrl(
                    "http://127.0.0.1:" + server.getAddress().getPort());
            properties.getTelegram().setBotToken("test-bot-token");
            properties.getTelegram().setChatId("-100123456");
            AlertNotificationChannelClient client = new AlertNotificationChannelClient(
                    properties, new RestTemplateBuilder());

            AlertNotificationChannelClient.DeliveryAttempt attempt = client.sendPayload(
                    AlertNotificationRoutingService.CHANNEL_TELEGRAM,
                    client.preparePayload(AlertNotificationRoutingService.CHANNEL_TELEGRAM,
                            AlertRecord.builder().alertId("alert-rate-limited").build(), "operator"),
                    "alert-rate-limited");

            assertEquals(AlertNotificationRoutingService.STATUS_FAILED, attempt.status());
            assertEquals("EXTERNAL_DELIVERY_FAILED_429", attempt.reason());
        } finally {
            server.stop(0);
        }
    }

    private static void captureRequest(
            HttpExchange exchange,
            AtomicReference<String> requestPath,
            AtomicReference<String> authorization,
            AtomicReference<String> idempotencyKey,
            AtomicReference<Map<String, Object>> requestBody) throws IOException {
        requestPath.set(exchange.getRequestURI().getPath());
        authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
        idempotencyKey.set(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
        requestBody.set(OBJECT_MAPPER.readValue(
                exchange.getRequestBody(), new TypeReference<Map<String, Object>>() { }));
        byte[] response = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, response.length);
        exchange.getResponseBody().write(response);
        exchange.close();
    }
}
