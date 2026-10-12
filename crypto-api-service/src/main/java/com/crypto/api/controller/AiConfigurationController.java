package com.crypto.api.controller;

import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 管理员只读配置边界；不转发未知字段，不发起模型探测或配置写入。 */
@RestController
@RequestMapping("/api/admin/settings/ai")
@PreAuthorize("hasRole('ADMIN')")
public class AiConfigurationController {
    private final CognitionSidecarGateway gateway;

    public AiConfigurationController(CognitionSidecarGateway gateway) {
        this.gateway = gateway;
    }

    @GetMapping
    public ResponseEntity<JsonNode> read() {
        if (!gateway.isEnabled()) return failure(503, "SIDECAR_DISABLED");
        try {
            return ResponseEntity.ok().header("Cache-Control", "no-store")
                    .body(sanitize(gateway.get("/internal/configuration/llm")));
        } catch (RuntimeException exception) {
            // 不把远端异常消息、地址或响应体带回浏览器。
            return failure(502, "CONFIGURATION_UNAVAILABLE");
        }
    }

    private static ResponseEntity<JsonNode> failure(int status, String reason) {
        ObjectNode body = JsonNodeFactory.instance.objectNode();
        body.put("code", status).put("reason", reason);
        return ResponseEntity.status(status).header("Cache-Control", "no-store").body(body);
    }

    private static ObjectNode sanitize(JsonNode raw) {
        if (raw == null || !raw.isObject()) throw new IllegalArgumentException();
        ObjectNode safe = JsonNodeFactory.instance.objectNode();
        for (String key : new String[]{"configurationSource", "connectivity", "evidenceValidation"}) {
            String expected = key.equals("configurationSource") ? "PROCESS_SETTINGS" : "NOT_TESTED";
            if (!expected.equals(raw.path(key).asText())) throw new IllegalArgumentException();
            safe.put(key, expected);
        }
        copyBoolean(raw, safe, "forcedOff");
        copyBoolean(raw, safe, "canAttemptLlm");
        copyInteger(raw, safe, "timeoutSeconds", 1, 300);
        copyInteger(raw, safe, "maxRetries", 0, 10);
        JsonNode providers = raw.path("providers");
        if (!providers.isArray() || providers.size() != 2) throw new IllegalArgumentException();
        var output = safe.putArray("providers");
        boolean configured = false;
        for (int i = 0; i < 2; i++) {
            JsonNode source = providers.get(i);
            String slot = i == 0 ? "primary" : "secondary";
            if (!slot.equals(source.path("slot").asText())) throw new IllegalArgumentException();
            ObjectNode provider = output.addObject().put("slot", slot);
            for (String key : new String[]{"hasEndpoint", "hasModel", "hasKey", "configured"}) {
                copyBoolean(source, provider, key);
            }
            boolean complete = provider.path("hasEndpoint").asBoolean()
                    && provider.path("hasModel").asBoolean() && provider.path("hasKey").asBoolean();
            if (complete != provider.path("configured").asBoolean()) throw new IllegalArgumentException();
            configured |= complete;
        }
        if (safe.path("canAttemptLlm").asBoolean() != (configured && !safe.path("forcedOff").asBoolean())) {
            throw new IllegalArgumentException();
        }
        return safe;
    }

    private static void copyBoolean(JsonNode source, ObjectNode target, String key) {
        if (!source.path(key).isBoolean()) throw new IllegalArgumentException();
        target.put(key, source.path(key).asBoolean());
    }

    private static void copyInteger(JsonNode source, ObjectNode target, String key, int min, int max) {
        JsonNode value = source.path(key);
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < min || value.intValue() > max) {
            throw new IllegalArgumentException();
        }
        target.put(key, value.intValue());
    }
}
