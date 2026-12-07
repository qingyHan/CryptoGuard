package com.crypto.api.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Set;

@Slf4j
@Service
public class KpiEventService {

    private static final int MAX_EVENT_TYPE_LENGTH = 64;
    private static final int MAX_EXTRA_JSON_LENGTH = 16_384;
    private static final String CLIENT_SOURCE = "CLIENT_INTERACTION";
    private static final String CLIENT_EXTRA_FALLBACK = "{\"source\":\"" + CLIENT_SOURCE + "\"}";
    private enum EventOrigin { SERVER, CLIENT }
    private static final Set<String> CLIENT_CONTROLLED_RESULT_FIELDS = Set.of(
            "resultTotalReturnPct", "resultMaxDrawdownPct", "resultWinRatePct",
            "resultTotalTrades", "resultFinalCapital", "signal", "decisionTraceId",
            "decisionTriggerTimestamp", "tenantId", "tenant_id");

    private final JdbcTemplate clickHouseJdbcTemplate;
    private final ObjectMapper objectMapper;
    private final Counter invalidOrNonObjectExtraJsonCounter;
    private final Counter serializationFailedExtraJsonCounter;

    public KpiEventService(
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            ObjectMapper objectMapper,
            MeterRegistry meterRegistry
    ) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.objectMapper = objectMapper;
        this.invalidOrNonObjectExtraJsonCounter = Counter.builder("kpi.event.extra_json.normalized")
                .description("KPI event extra_json payloads normalized before persistence")
                .tag("reason", "invalid_or_non_object")
                .register(meterRegistry);
        this.serializationFailedExtraJsonCounter = Counter.builder("kpi.event.extra_json.normalized")
                .description("KPI event extra_json payloads normalized before persistence")
                .tag("reason", "serialization_failed")
                .register(meterRegistry);
    }

    public void recordEvent(
            String eventType,
            String alertId,
            String symbol,
            Long latencyMs,
            Long clientTs,
            Map<String, Object> extra,
            Long tenantId
    ) {
        try {
            String extraJson = serializeExtraJson(extra);
            persist(eventType, alertId, symbol, latencyMs, clientTs, EventOrigin.SERVER, extraJson, tenantId);
        } catch (Exception e) {
            log.info("[KPI Event][fallback-log] type={} alertId={} symbol={} reason={}",
                    eventType, alertId, symbol, e.getClass().getSimpleName());
        }
    }

    private void persist(
            String eventType,
            String alertId,
            String symbol,
            Long latencyMs,
            Long clientTs,
            EventOrigin origin,
            String extraJson,
            Long tenantId
    ) {
        String normalizedEventType = eventType == null ? "" : eventType.trim();
        if (tenantId == null || tenantId <= 0 || normalizedEventType.isBlank()
                || normalizedEventType.length() > MAX_EVENT_TYPE_LENGTH) {
            return;
        }
        try {
            String sql = "INSERT INTO cog_kpi_event " +
                    "(event_time, event_type, alert_id, symbol, latency_ms, client_ts, extra_json, event_origin, tenant_id) " +
                    "VALUES (now64(3), ?, ?, ?, ?, ?, ?, ?, ?)";
            clickHouseJdbcTemplate.update(sql, normalizedEventType, alertId, symbol, latencyMs, clientTs, extraJson,
                    origin.name(), tenantId);
        } catch (Exception e) {
            log.info("[KPI Event][fallback-log] type={} alertId={} symbol={} latencyMs={} clientTs={}",
                    normalizedEventType, alertId, symbol, latencyMs, clientTs);
            if (log.isDebugEnabled()) {
                log.debug("KPI event write failed: {}", e.getClass().getSimpleName());
            }
        }
    }

    /**
     * 记录来自浏览器的交互事实。客户端可以上报查看、点击和耗时，但不能写入
     * 会被回测/决策 KPI 当作服务端结果的收益、信号或 trace 字段。
     */
    public void recordClientEvent(
            String eventType,
            String alertId,
            String symbol,
            Long latencyMs,
            Long clientTs,
            String extraJson,
            Long tenantId
    ) {
        String sanitized = sanitizeClientExtra(extraJson);
        persist(eventType, alertId, symbol, latencyMs, clientTs, EventOrigin.CLIENT, sanitized, tenantId);
    }

    private String sanitizeClientExtra(String extraJson) {
        String normalized = normalizeExtraJson(extraJson);
        try {
            JsonNode node = objectMapper.readTree(normalized);
            if (!(node instanceof ObjectNode object)) {
                return CLIENT_EXTRA_FALLBACK;
            }
            CLIENT_CONTROLLED_RESULT_FIELDS.forEach(object::remove);
            object.put("source", CLIENT_SOURCE);
            String marked = object.toString();
            if (marked.length() > MAX_EXTRA_JSON_LENGTH) {
                invalidOrNonObjectExtraJsonCounter.increment();
                return CLIENT_EXTRA_FALLBACK;
            }
            return marked;
        } catch (Exception e) {
            serializationFailedExtraJsonCounter.increment();
            return CLIENT_EXTRA_FALLBACK;
        }
    }

    private String normalizeExtraJson(String extraJson) {
        if (extraJson == null || extraJson.isBlank()) {
            return "{}";
        }
        String candidate = extraJson.trim();
        if (candidate.length() > MAX_EXTRA_JSON_LENGTH) {
            invalidOrNonObjectExtraJsonCounter.increment();
            return "{}";
        }
        try {
            JsonNode node = objectMapper.readTree(candidate);
            if (node != null && node.isObject()) {
                return candidate;
            }
            invalidOrNonObjectExtraJsonCounter.increment();
            return "{}";
        } catch (Exception e) {
            invalidOrNonObjectExtraJsonCounter.increment();
            if (log.isDebugEnabled()) {
                log.debug("KPI event extra_json is not a JSON object, fallback to empty object: {}",
                        e.getClass().getSimpleName());
            }
            return "{}";
        }
    }

    private String serializeExtraJson(Map<String, Object> extra) {
        if (extra == null) {
            return "{}";
        }
        try {
            return normalizeExtraJson(objectMapper.writeValueAsString(extra));
        } catch (Exception e) {
            serializationFailedExtraJsonCounter.increment();
            if (log.isDebugEnabled()) {
                log.debug("KPI event extra_json serialization failed, fallback to empty object: {}",
                        e.getClass().getSimpleName());
            }
            return "{}";
        }
    }
}
