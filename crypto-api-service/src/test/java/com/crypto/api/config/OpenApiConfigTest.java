package com.crypto.api.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import org.junit.jupiter.api.Test;
import org.springdoc.core.customizers.OpenApiCustomizer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenApiConfigTest {

    @Test
    void deprecatedCustomizerShouldMarkLegacyOperationOnly() {
        // 生产弃用清单当前为空；用注入的合成清单验证 customizer 正确标注 deprecated。
        java.time.ZonedDateTime sunset =
                java.time.ZonedDateTime.of(2026, 9, 5, 0, 0, 0, 0, java.time.ZoneOffset.UTC);
        DeprecatedApiRegistry registry = new DeprecatedApiRegistry(java.util.List.of(
                new DeprecatedApiEndpoint(org.springframework.http.HttpMethod.GET,
                        "/api/legacy/thing", "/api/things",
                        sunset, "replaced-by-canonical-resource", "demo")));

        OpenAPI openAPI = new OpenAPI()
                .paths(new Paths()
                        .addPathItem("/api/legacy/thing",
                                new PathItem().get(new Operation().description("Legacy route")))
                        .addPathItem("/api/things",
                                new PathItem().get(new Operation().description("Canonical route"))));
        OpenApiCustomizer customizer = new OpenApiConfig().deprecatedApiOpenApiCustomizer(registry);

        customizer.customise(openAPI);

        Operation legacy = openAPI.getPaths().get("/api/legacy/thing").getGet();
        Operation stable = openAPI.getPaths().get("/api/things").getGet();

        assertTrue(legacy.getDeprecated());
        assertEquals("deprecated", legacy.getExtensions().get("x-api-status"));
        assertEquals("/api/things", legacy.getExtensions().get("x-successor-path"));
        assertTrue(legacy.getDescription().contains("/api/things"));
        assertFalse(Boolean.TRUE.equals(stable.getDeprecated()));
    }

    @Test
    void cognitionKpiSemanticModeCustomizerShouldDocumentAllowedValues() {
        OpenAPI openAPI = new OpenAPI()
                .components(new Components()
                        .addSchemas("CognitionKpiResponse", new Schema<>()
                                .addProperty("paperTradingOutcomeMode", new Schema<>().type("string"))
                                .addProperty("paperTradingRiskMetricType", new Schema<>().type("string"))
                                .addProperty("paperTradingFixedHorizonOutcomeMode", new Schema<>().type("string"))
                                .addProperty("paperTradingFixedHorizonRiskMetricType", new Schema<>().type("string"))
                                .addProperty("paperTradingScopeFeedMode", new Schema<>().type("string"))
                                .addProperty("decisionQualityReadinessStatus", new Schema<>().type("string"))
                                .addProperty("decisionQualityScopeWindowAnchor", new Schema<>().type("string")))
                        .addSchemas("DecisionQualitySourceKpi", new Schema<>()
                                .addProperty("decisionSource", new Schema<>().type("string"))
                                .addProperty("readinessStatus", new Schema<>().type("string")))
                        .addSchemas("DecisionQualityHorizonKpi", new Schema<>()
                                .addProperty("decisionSource", new Schema<>().type("string"))
                                .addProperty("statisticalStatus", new Schema<>().type("string"))
                                .addProperty("driftStatus", new Schema<>().type("string"))))
                .paths(new Paths()
                        .addPathItem("/api/cognition/kpi",
                                new PathItem().get(new Operation()
                                        .addParametersItem(new Parameter()
                                                .name("paperTradingFeedMode")
                                                .schema(new Schema<>().type("string")))
                                        .addParametersItem(new Parameter()
                                                .name("decisionQualityWindowAnchor")
                                                .schema(new Schema<>().type("string"))))));
        OpenApiCustomizer customizer = new OpenApiConfig().cognitionKpiSemanticModeOpenApiCustomizer();

        customizer.customise(openAPI);

        Schema<?> responseSchema = openAPI.getComponents().getSchemas().get("CognitionKpiResponse");
        Schema<?> outcomeMode = responseSchema.getProperties().get("paperTradingOutcomeMode");
        Schema<?> riskMetricType = responseSchema.getProperties().get("paperTradingRiskMetricType");
        Schema<?> fixedHorizonOutcomeMode =
                responseSchema.getProperties().get("paperTradingFixedHorizonOutcomeMode");
        Schema<?> fixedHorizonRiskMetricType =
                responseSchema.getProperties().get("paperTradingFixedHorizonRiskMetricType");
        Schema<?> paperTradingScopeFeedMode =
                responseSchema.getProperties().get("paperTradingScopeFeedMode");
        Schema<?> decisionQualityReadinessStatus =
                responseSchema.getProperties().get("decisionQualityReadinessStatus");
        Schema<?> decisionQualityScopeWindowAnchor =
                responseSchema.getProperties().get("decisionQualityScopeWindowAnchor");
        Schema<?> sourceSchema = openAPI.getComponents()
                .getSchemas()
                .get("DecisionQualitySourceKpi");
        Schema<?> sourceDecisionSource = sourceSchema.getProperties().get("decisionSource");
        Schema<?> sourceReadinessStatus = sourceSchema.getProperties().get("readinessStatus");
        Schema<?> horizonSchema = openAPI.getComponents()
                .getSchemas()
                .get("DecisionQualityHorizonKpi");

        assertEquals(java.util.List.of("CUMULATIVE_SNAPSHOT"), outcomeMode.getEnum());
        assertTrue(outcomeMode.getDescription().contains("cumulative snapshot"));
        assertEquals(java.util.List.of("SNAPSHOT_MAX_DRAWDOWN"), riskMetricType.getEnum());
        assertTrue(riskMetricType.getDescription().contains("Max Adverse Excursion"));
        assertEquals(java.util.List.of("FIXED_HORIZON"), fixedHorizonOutcomeMode.getEnum());
        assertTrue(fixedHorizonOutcomeMode.getDescription().contains("read-only kline replay"));
        assertEquals(java.util.List.of("MAX_ADVERSE_EXCURSION"), fixedHorizonRiskMetricType.getEnum());
        assertTrue(fixedHorizonRiskMetricType.getDescription().contains("Max Adverse Excursion"));
        assertEquals(java.util.List.of("ALL", "REALTIME", "MANUAL_DEBUG"), paperTradingScopeFeedMode.getEnum());
        assertTrue(paperTradingScopeFeedMode.getDescription().contains("normalized paper trading feed mode"));
        assertEquals(
                java.util.List.of("READY", "INSUFFICIENT_SAMPLE", "NO_OUTCOME", "HIGH_SYNTHETIC"),
                decisionQualityReadinessStatus.getEnum()
        );
        assertTrue(decisionQualityReadinessStatus.getDescription().contains("read-only readiness"));
        assertEquals(
                java.util.List.of("READY", "INSUFFICIENT_SAMPLE", "NO_OUTCOME", "HIGH_SYNTHETIC"),
                sourceReadinessStatus.getEnum()
        );
        assertTrue(sourceReadinessStatus.getDescription().contains("read-only readiness"));
        assertEquals(
                java.util.List.of("AGENT_CHAT", "PAPER_TRADING", "ALERT_WHY", "MODEL_SIGNAL", "UNKNOWN"),
                sourceDecisionSource.getEnum()
        );
        assertTrue(sourceDecisionSource.getDescription().contains("decision quality source"));
        assertEquals(
                java.util.List.of("READY", "INSUFFICIENT_SAMPLE", "NO_ELIGIBLE_OUTCOME"),
                horizonSchema.getProperties().get("statisticalStatus").getEnum()
        );
        assertEquals(
                java.util.List.of("NOT_EVALUATED", "STABLE", "WARNING"),
                horizonSchema.getProperties().get("driftStatus").getEnum()
        );
        assertEquals(
                java.util.List.of("DECISION_TRIGGER_TS_MS", "OUTCOME_EVALUATED_AT_MS"),
                decisionQualityScopeWindowAnchor.getEnum()
        );
        assertTrue(decisionQualityScopeWindowAnchor.getDescription().contains("selected window anchor"));

        Schema<?> feedModeParam = openAPI.getPaths()
                .get("/api/cognition/kpi")
                .getGet()
                .getParameters()
                .stream()
                .filter(parameter -> "paperTradingFeedMode".equals(parameter.getName()))
                .findFirst()
                .orElseThrow()
                .getSchema();
        assertEquals(java.util.List.of("REALTIME", "MANUAL_DEBUG"), feedModeParam.getEnum());
        assertTrue(feedModeParam.getDescription().contains("paper trading feed mode"));

        Schema<?> windowAnchorParam = openAPI.getPaths()
                .get("/api/cognition/kpi")
                .getGet()
                .getParameters()
                .stream()
                .filter(parameter -> "decisionQualityWindowAnchor".equals(parameter.getName()))
                .findFirst()
                .orElseThrow()
                .getSchema();
        assertEquals(
                java.util.List.of("DECISION_TRIGGER_TS_MS", "OUTCOME_EVALUATED_AT_MS"),
                windowAnchorParam.getEnum()
        );
        assertTrue(windowAnchorParam.getDescription().contains("trigger time"));
        assertTrue(windowAnchorParam.getDescription().contains("outcome evaluation time"));
    }
}
