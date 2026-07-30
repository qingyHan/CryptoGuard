package com.crypto.api.config;

import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.servers.Server;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.Map;

/**
 * OpenAPI (Swagger) 配置
 * <p>
 * 配置OpenAPI文档，包括标题、版本、描述、联系人、许可证等
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Configuration
public class OpenApiConfig {

    private static final List<String> DECISION_QUALITY_WINDOW_ANCHOR_VALUES =
            List.of("DECISION_TRIGGER_TS_MS", "OUTCOME_EVALUATED_AT_MS");
    private static final List<String> DECISION_QUALITY_READINESS_STATUS_VALUES =
            List.of("READY", "INSUFFICIENT_SAMPLE", "NO_OUTCOME", "HIGH_SYNTHETIC");
    private static final List<String> DECISION_QUALITY_SOURCE_VALUES =
            List.of("AGENT_CHAT", "PAPER_TRADING", "ALERT_WHY", "MODEL_SIGNAL", "UNKNOWN");
    private static final List<String> DECISION_QUALITY_HORIZON_STATISTICAL_STATUS_VALUES =
            List.of("READY", "INSUFFICIENT_SAMPLE", "NO_ELIGIBLE_OUTCOME");
    private static final List<String> DECISION_QUALITY_HORIZON_DRIFT_STATUS_VALUES =
            List.of("NOT_EVALUATED", "STABLE", "WARNING");
    private static final List<String> PAPER_TRADING_FEED_MODE_VALUES =
            List.of("REALTIME", "MANUAL_DEBUG");
    private static final List<String> PAPER_TRADING_SCOPE_FEED_MODE_VALUES =
            List.of("ALL", "REALTIME", "MANUAL_DEBUG");
    private static final List<String> PAPER_TRADING_FIXED_HORIZON_READINESS_STATUS_VALUES =
            List.of("READY", "NO_SAMPLE", "UNAVAILABLE");

    @Value("${server.port:8080}")
    private int serverPort;

    /**
     * 配置OpenAPI文档
     * <p>
     * 设置API文档的基本信息，包括标题、版本、描述、联系方式和许可证，
     * 同时配置服务器地址，支持本地开发环境和生产环境
     *
     * @return OpenAPI配置对象
     */
    @Bean
    public OpenAPI customOpenAPI() {
        return new OpenAPI()
                .info(new Info()
                        .title("加密货币实时预警系统 API")
                        .version("1.0.0")
                        .description("""
                                # 功能概述

                                本系统提供以下核心API：

                                - **市场数据**: K线数据查询、实时价格
                                - **预警管理**: 预警规则配置、预警记录查询
                                - **策略回测**: MACD/RSI策略回测
                                - **数据流监控**: Kafka/Flink运行状态

                                ## 认证方式

                                所有非公开接口需要JWT Token认证
                                """)
                        .contact(new Contact()
                                .name("Crypto Analysis Team")
                                .email("crypto@example.com"))
                        .license(new License()
                                .name("MIT License")
                                .url("https://opensource.org/licenses/MIT")))
                .servers(List.of(
                        new Server()
                                .url("http://localhost:" + serverPort)
                                .description("本地开发环境"),
                        new Server()
                                .url("http://api.crypto.example.com")
                                .description("生产环境")));
    }

    @Bean
    public OpenApiCustomizer deprecatedApiOpenApiCustomizer(DeprecatedApiRegistry deprecatedApiRegistry) {
        return openApi -> {
            if (openApi.getPaths() == null) {
                return;
            }
            for (DeprecatedApiEndpoint endpoint : deprecatedApiRegistry.endpoints()) {
                PathItem pathItem = openApi.getPaths().get(endpoint.legacyPath());
                if (pathItem == null) {
                    continue;
                }
                Operation operation = pathItem.readOperationsMap()
                        .get(PathItem.HttpMethod.valueOf(endpoint.method().name()));
                if (operation == null) {
                    continue;
                }
                operation.setDeprecated(true);
                operation.addExtension("x-api-status", "deprecated");
                operation.addExtension("x-successor-path", endpoint.targetPath());
                operation.addExtension("x-sunset", endpoint.sunsetHeaderValue());
                operation.addExtension("x-deprecated-reason", endpoint.reason());
                operation.setDescription(appendDeprecationNotice(operation.getDescription(), endpoint));
            }
        };
    }

    @Bean
    public OpenApiCustomizer cognitionKpiSemanticModeOpenApiCustomizer() {
        return openApi -> {
            applyCognitionKpiResponseSemanticEnums(openApi);
            applyDecisionQualitySourceKpiSemanticEnums(openApi);
            applyDecisionQualityHorizonKpiSemanticEnums(openApi);
            applyCognitionKpiQueryParameterEnums(openApi);
        };
    }

    private void applyCognitionKpiResponseSemanticEnums(OpenAPI openApi) {
        Schema<?> kpiSchema = componentSchema(openApi, "CognitionKpiResponse");
        if (kpiSchema == null || kpiSchema.getProperties() == null) {
            return;
        }
        applySingleValueEnum(
                kpiSchema.getProperties(),
                "paperTradingOutcomeMode",
                "CUMULATIVE_SNAPSHOT",
                "Paper trading outcome is the simulated account cumulative snapshot, not fixed-horizon outcome."
        );
        applySingleValueEnum(
                kpiSchema.getProperties(),
                "paperTradingRiskMetricType",
                "SNAPSHOT_MAX_DRAWDOWN",
                "Paper trading risk uses cumulative max drawdown snapshot, not Max Adverse Excursion."
        );
        applySingleValueEnum(
                kpiSchema.getProperties(),
                "paperTradingFixedHorizonOutcomeMode",
                "FIXED_HORIZON",
                "Paper trading fixed-horizon outcome is derived from read-only kline replay."
        );
        applySingleValueEnum(
                kpiSchema.getProperties(),
                "paperTradingFixedHorizonRiskMetricType",
                "MAX_ADVERSE_EXCURSION",
                "Paper trading fixed-horizon risk uses Max Adverse Excursion."
        );
        applyStringEnum(
                kpiSchema.getProperties(),
                "paperTradingFixedHorizonReadinessStatus",
                PAPER_TRADING_FIXED_HORIZON_READINESS_STATUS_VALUES,
                "Paper trading fixed-horizon read-only replay readiness status."
        );
        applyStringEnum(
                kpiSchema.getProperties(),
                "paperTradingScopeFeedMode",
                PAPER_TRADING_SCOPE_FEED_MODE_VALUES,
                "Server-normalized paper trading feed mode scope used by the KPI response."
        );
        applyStringEnum(
                kpiSchema.getProperties(),
                "decisionQualityReadinessStatus",
                DECISION_QUALITY_READINESS_STATUS_VALUES,
                "Decision quality read-only readiness status for sample, outcome, and synthetic exposure checks."
        );
        applyStringEnum(
                kpiSchema.getProperties(),
                "decisionQualityScopeWindowAnchor",
                DECISION_QUALITY_WINDOW_ANCHOR_VALUES,
                "Decision quality selected window anchor echoed by the response."
        );
    }

    private void applyDecisionQualitySourceKpiSemanticEnums(OpenAPI openApi) {
        Schema<?> sourceSchema = componentSchema(openApi, "DecisionQualitySourceKpi");
        if (sourceSchema == null || sourceSchema.getProperties() == null) {
            return;
        }
        applyStringEnum(
                sourceSchema.getProperties(),
                "decisionSource",
                DECISION_QUALITY_SOURCE_VALUES,
                "decision quality source bucket from the unified read model."
        );
        applyStringEnum(
                sourceSchema.getProperties(),
                "readinessStatus",
                DECISION_QUALITY_READINESS_STATUS_VALUES,
                "Decision quality source read-only readiness status for sample, outcome, and synthetic exposure checks."
        );
    }

    private void applyDecisionQualityHorizonKpiSemanticEnums(OpenAPI openApi) {
        Schema<?> horizonSchema = componentSchema(openApi, "DecisionQualityHorizonKpi");
        if (horizonSchema == null || horizonSchema.getProperties() == null) {
            return;
        }
        applyStringEnum(
                horizonSchema.getProperties(),
                "decisionSource",
                DECISION_QUALITY_SOURCE_VALUES,
                "decision quality source bucket for the fixed outcome horizon."
        );
        applyStringEnum(
                horizonSchema.getProperties(),
                "statisticalStatus",
                DECISION_QUALITY_HORIZON_STATISTICAL_STATUS_VALUES,
                "Statistical readiness after excluding synthetic outcomes and enforcing the minimum sample size."
        );
        applyStringEnum(
                horizonSchema.getProperties(),
                "driftStatus",
                DECISION_QUALITY_HORIZON_DRIFT_STATUS_VALUES,
                "Paired-window mean net-return drift status."
        );
    }

    private Schema<?> componentSchema(OpenAPI openApi, String schemaName) {
        if (openApi.getComponents() == null || openApi.getComponents().getSchemas() == null) {
            return null;
        }
        return openApi.getComponents().getSchemas().get(schemaName);
    }

    private void applyCognitionKpiQueryParameterEnums(OpenAPI openApi) {
        if (openApi.getPaths() == null) {
            return;
        }
        PathItem pathItem = openApi.getPaths().get("/api/cognition/kpi");
        if (pathItem == null || pathItem.getGet() == null || pathItem.getGet().getParameters() == null) {
            return;
        }
        applyParameterEnum(
                pathItem.getGet().getParameters(),
                "paperTradingFeedMode",
                PAPER_TRADING_FEED_MODE_VALUES,
                "paper trading feed mode filter."
        );
        applyParameterEnum(
                pathItem.getGet().getParameters(),
                "decisionQualityWindowAnchor",
                DECISION_QUALITY_WINDOW_ANCHOR_VALUES,
                "Decision quality lookback anchor: trigger time or outcome evaluation time."
        );
    }

    private void applyParameterEnum(
            List<Parameter> parameters,
            String parameterName,
            List<String> enumValues,
            String description
    ) {
        for (Parameter parameter : parameters) {
            if (!parameterName.equals(parameter.getName())) {
                continue;
            }
            parameter.setSchema(new StringSchema()
                    ._enum(enumValues)
                    .description(description));
            return;
        }
    }

    private void applySingleValueEnum(
            Map<String, Schema> properties,
            String fieldName,
            String enumValue,
            String description
    ) {
        if (!properties.containsKey(fieldName)) {
            return;
        }
        applyStringEnum(properties, fieldName, List.of(enumValue), description);
    }

    private void applyStringEnum(
            Map<String, Schema> properties,
            String fieldName,
            List<String> enumValues,
            String description
    ) {
        if (!properties.containsKey(fieldName)) {
            return;
        }
        properties.put(fieldName, new StringSchema()
                ._enum(enumValues)
                .description(description));
    }

    private String appendDeprecationNotice(String description, DeprecatedApiEndpoint endpoint) {
        String notice = "Deprecated. Use `" + endpoint.targetPath() + "` instead. "
                + "Sunset: " + endpoint.sunsetHeaderValue() + ". Reason: " + endpoint.reason() + ".";
        if (description == null || description.isBlank()) {
            return notice;
        }
        if (description.contains("x-successor-path") || description.contains(endpoint.targetPath())) {
            return description;
        }
        return description + "\n\n" + notice;
    }
}
