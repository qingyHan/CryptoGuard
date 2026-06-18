package com.crypto.api.controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.crypto.api.dto.ApiResponse;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.service.DqAutonomyMonitorService;
import com.crypto.api.service.DqIncidentMonitorService;
import com.crypto.api.service.LatencyMonitorService;
import com.crypto.api.service.ReleaseGateService;
import com.crypto.api.service.support.SchedulerCoordinatorMonitorService;
import com.crypto.common.utils.MonitoringUtils;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 统一监控接口。
 */
@RestController
@RequestMapping("/api/monitor")
public class MonitorController {

    private static final TypeReference<Map<String, Object>> STRING_OBJECT_MAP_TYPE = new TypeReference<>() {
    };

    private final RedisTemplate<String, Object> redisTemplate;
    private final DataFlowMonitorController dataFlowMonitorController;
    private final ClickHouseRepository clickHouseRepository;
    private final LatencyMonitorService latencyMonitorService;
    private final ReleaseGateService releaseGateService;
    private final DqIncidentMonitorService dqIncidentMonitorService;
    private final DqAutonomyMonitorService dqAutonomyMonitorService;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 源心跳过期阈值，与 collector {@code collector.source-health.health-stale-ms} 默认值对齐。 */
    private static final long SOURCE_HEARTBEAT_STALE_MS = 180_000L;

    public MonitorController(RedisTemplate<String, Object> redisTemplate,
            DataFlowMonitorController dataFlowMonitorController,
            ClickHouseRepository clickHouseRepository,
            LatencyMonitorService latencyMonitorService,
            ReleaseGateService releaseGateService,
            DqIncidentMonitorService dqIncidentMonitorService,
            DqAutonomyMonitorService dqAutonomyMonitorService) {
        this.redisTemplate = redisTemplate;
        this.dataFlowMonitorController = dataFlowMonitorController;
        this.clickHouseRepository = clickHouseRepository;
        this.latencyMonitorService = latencyMonitorService;
        this.releaseGateService = releaseGateService;
        this.dqIncidentMonitorService = dqIncidentMonitorService;
        this.dqAutonomyMonitorService = dqAutonomyMonitorService;
    }

    @GetMapping("/latency")
    public ApiResponse<Map<String, Object>> latency() {
        Map<String, Object> data = new HashMap<>();
        data.put("sourceToFusedP95Ms", MonitoringUtils.toLong(redisTemplate.opsForValue().get("monitor:latency:source_to_fused:p95")));
        data.put("sourceToAlertP95Ms", MonitoringUtils.toLong(redisTemplate.opsForValue().get("monitor:latency:source_to_alert:p95")));
        data.put("timestamp", System.currentTimeMillis());
        return ApiResponse.success(data);
    }

    /**
     * 管道数据新鲜度端点
     * 报告各层表（ODS/DWS/ADS）的数据延迟和状态
     */
    @GetMapping("/freshness")
    public ApiResponse<Map<String, LatencyMonitorService.LatencySnapshot>> freshness() {
        return ApiResponse.success(latencyMonitorService.getLatencySnapshots());
    }

    @GetMapping("/dq")
    public ApiResponse<Map<String, Object>> dq() {
        Map<String, Object> data = new HashMap<>();
        double avgScore = MonitoringUtils.toDouble(redisTemplate.opsForValue().get("monitor:dq:avg_score"));
        double missingRate = MonitoringUtils.toDouble(redisTemplate.opsForValue().get("monitor:dq:missing_rate"));
        double outlierRate = MonitoringUtils.toDouble(redisTemplate.opsForValue().get("monitor:dq:outlier_rate"));
        double coverage = 1.0 - missingRate;
        if (coverage < 0) {
            coverage = 0.0;
        } else if (coverage > 1.0) {
            coverage = 1.0;
        }
        data.put("avgScore", avgScore);
        data.put("missingRate", missingRate);
        data.put("outlierRate", outlierRate);
        data.put("coverage", coverage);
        data.put("timestamp", System.currentTimeMillis());
        return ApiResponse.success(data);
    }

    @GetMapping("/dq/trend")
    public ApiResponse<List<Map<String, Object>>> dqTrend(@RequestParam(defaultValue = "120") int limit) {
        int safeLimit = Math.max(10, Math.min(limit, 500));
        List<Map<String, Object>> rows = clickHouseRepository.queryDqMetrics(safeLimit);
        return ApiResponse.success(rows);
    }

    @GetMapping("/dq/incident")
    public ApiResponse<DqIncidentMonitorService.DqIncidentSnapshot> dqIncident() {
        return ApiResponse.success(dqIncidentMonitorService.getCurrentSnapshot());
    }

    @GetMapping("/dq/remediation")
    public ApiResponse<DqIncidentMonitorService.DqRemediationPlan> dqRemediation() {
        return ApiResponse.success(dqIncidentMonitorService.getCurrentRemediationPlan());
    }

    @GetMapping("/dq/autonomy")
    public ApiResponse<DqAutonomyMonitorService.DqAutonomySnapshot> dqAutonomy() {
        return ApiResponse.success(dqAutonomyMonitorService.evaluate());
    }

    @GetMapping("/dq/remediation/history")
    public ApiResponse<List<Map<String, Object>>> dqRemediationHistory(
            @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.success(dqIncidentMonitorService.getRecentRemediationAudits(limit));
    }

    @GetMapping("/dq/remediation/manual")
    public ApiResponse<DqIncidentMonitorService.DqManualOverrideSnapshot> dqManualOverride() {
        return ApiResponse.success(dqIncidentMonitorService.getCurrentManualOverride());
    }

    @GetMapping("/dq/remediation/manual/history")
    public ApiResponse<List<Map<String, Object>>> dqManualOverrideHistory(
            @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.success(dqIncidentMonitorService.getRecentManualOverrideAudits(limit));
    }

    @PostMapping("/dq/remediation/manual")
    public ApiResponse<DqIncidentMonitorService.DqManualOverrideSnapshot> applyDqManualOverride(
            @RequestBody(required = false) DqManualOverrideRequest request) {
        DqIncidentMonitorService.DqManualOverrideSnapshot snapshot = dqIncidentMonitorService.applyManualOverride(
                new DqIncidentMonitorService.DqManualOverrideCommand(
                        request == null ? "" : request.operator(),
                        request == null ? "" : request.note(),
                        request == null ? "" : request.ticketId(),
                        request == null ? "" : request.exchange(),
                        request == null ? List.of() : request.suppressedSymbols(),
                        request != null && request.forceLoadShedding(),
                        request != null && request.pauseExchange(),
                        request == null || request.holdMs() == null ? 0L : request.holdMs()));
        return ApiResponse.success("DQ manual override applied", snapshot);
    }

    @PostMapping("/dq/remediation/manual/release")
    public ApiResponse<DqIncidentMonitorService.DqManualOverrideSnapshot> releaseDqManualOverride(
            @RequestBody(required = false) DqManualReleaseRequest request) {
        DqIncidentMonitorService.DqManualOverrideSnapshot snapshot = dqIncidentMonitorService.releaseManualOverride(
                new DqIncidentMonitorService.DqManualReleaseCommand(
                        request == null ? "" : request.operator(),
                        request == null ? "" : request.note(),
                        request == null ? "" : request.ticketId()));
        return ApiResponse.success("DQ manual override released", snapshot);
    }

    @GetMapping("/dq/incident/ack")
    public ApiResponse<DqIncidentMonitorService.DqIncidentAcknowledgement> dqIncidentAcknowledgement() {
        return ApiResponse.success(dqIncidentMonitorService.getCurrentAcknowledgement());
    }

    @GetMapping("/dq/incident/ack/history")
    public ApiResponse<List<Map<String, Object>>> dqIncidentAcknowledgementHistory(
            @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.success(dqIncidentMonitorService.getRecentAcknowledgementAudits(limit));
    }

    @GetMapping("/dq/incident/lifecycle/history")
    public ApiResponse<List<Map<String, Object>>> dqIncidentLifecycleHistory(
            @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.success(dqIncidentMonitorService.getRecentIncidentLifecycleAudits(limit));
    }

    @PostMapping("/dq/incident/ack")
    public ApiResponse<DqIncidentMonitorService.DqIncidentAcknowledgement> acknowledgeDqIncident(
            @RequestBody(required = false) DqIncidentAckRequest request) {
        DqIncidentMonitorService.DqIncidentAcknowledgement acknowledgement = dqIncidentMonitorService.acknowledgeIncident(
                new DqIncidentMonitorService.DqIncidentAckCommand(
                        request == null ? "" : request.operator(),
                        request == null ? "" : request.note(),
                        request == null ? "" : request.ticketId(),
                        request == null || request.holdMs() == null ? 0L : request.holdMs()));
        return ApiResponse.success("DQ incident acknowledged", acknowledgement);
    }

    @GetMapping("/pipeline")
    public ApiResponse<Map<String, Object>> pipeline() {
        return ApiResponse.success(dataFlowMonitorController.getDataFlowOverview());
    }

    @GetMapping("/scheduler")
    public ApiResponse<SchedulerCoordinatorMonitorService.CoordinatorHealthSnapshot> scheduler() {
        return ApiResponse.success(dataFlowMonitorController.getSchedulerStats());
    }

    @GetMapping("/release-gate")
    public ApiResponse<ReleaseGateService.ReleaseGateSnapshot> releaseGate() {
        return ApiResponse.success(releaseGateService.evaluate());
    }

    @GetMapping("/sources")
    public ApiResponse<Map<String, Object>> sources(@RequestParam(required = false) String sources) {
        Map<String, Object> payload = toMap(redisTemplate.opsForValue().get("monitor:source:health:global"));
        if (payload.isEmpty()) {
            payload = new LinkedHashMap<>();
            payload.put("trackedSymbols", 0);
            payload.put("activeSymbols", 0);
            payload.put("expectedSources", 3);
            payload.put("healthySymbols", 0);
            payload.put("degradedSymbols", 0);
            payload.put("globalCoverage", MonitoringUtils.toDouble(redisTemplate.opsForValue().get("monitor:source:coverage:global")));
            payload.put("sourceActiveSymbols", Map.of("okx", 0, "binance", 0, "bybit", 0));
            payload.put("updatedAt", System.currentTimeMillis());
            payload.put("status", "STARTING");
        } else {
            int activeSymbols = toInt(payload.get("activeSymbols"));
            int degradedSymbols = toInt(payload.get("degradedSymbols"));
            double globalCoverage = MonitoringUtils.toDouble(payload.get("globalCoverage"));
            double minHealthyCoverage = MonitoringUtils.toDouble(payload.get("minHealthyCoverage"));
            double degradedRatio = activeSymbols > 0 ? (double) degradedSymbols / activeSymbols : 0.0;
            double normalizedRatio = Math.round(degradedRatio * 10000.0d) / 10000.0d;

            String status;
            String statusReason;
            if (activeSymbols <= 0) {
                status = "STARTING";
                statusReason = "no-active-symbols";
            } else if (degradedSymbols <= 0) {
                status = "HEALTHY";
                statusReason = "all-symbols-healthy";
            } else if (normalizedRatio <= 0.05d && globalCoverage + 1e-6d >= minHealthyCoverage) {
                status = "HEALTHY";
                statusReason = "minor-degraded-ratio";
            } else {
                status = "DEGRADED";
                statusReason = "coverage-or-ratio-threshold-exceeded";
            }
            payload.put("degradedRatio", normalizedRatio);
            payload.put("status", status);
            payload.put("statusReason", statusReason);
            payload.putIfAbsent("updatedAt", System.currentTimeMillis());
        }
        enrichSelectedSourceHealth(payload, parseSources(sources));
        return ApiResponse.success(payload);
    }

    @GetMapping("/sources/trend")
    public ApiResponse<List<Map<String, Object>>> sourceTrend(@RequestParam(defaultValue = "120") int limit) {
        int safeLimit = Math.max(10, Math.min(limit, 500));
        List<Map<String, Object>> rows = clickHouseRepository.querySourceHealthMetrics(safeLimit);
        return ApiResponse.success(rows);
    }

    private int toInt(Object value) {
        if (value == null) {
            return 0;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(value.toString());
        } catch (Exception e) {
            return 0;
        }
    }

    private Set<String> parseSources(String sources) {
        Set<String> selected = new LinkedHashSet<>();
        if (sources != null && !sources.isBlank()) {
            for (String part : sources.split(",")) {
                String normalized = normalizeSource(part);
                if (normalized != null) {
                    selected.add(normalized);
                }
            }
        }
        if (selected.isEmpty()) {
            selected.add("okx");
            selected.add("binance");
            selected.add("bybit");
        }
        return selected;
    }

    private String normalizeSource(String source) {
        if (source == null || source.isBlank()) {
            return null;
        }
        return switch (source.trim().toLowerCase()) {
            case "okx", "binance", "bybit" -> source.trim().toLowerCase();
            default -> null;
        };
    }

    private void enrichSelectedSourceHealth(Map<String, Object> payload, Set<String> selectedSources) {
        Map<String, Object> activeSymbols = toMap(payload.get("sourceActiveSymbols"));
        Map<String, Object> connectivity = new LinkedHashMap<>();
        List<String> connectedSources = selectedSources.stream()
                .filter(source -> toInt(activeSymbols.get(source)) > 0)
                .toList();
        long now = System.currentTimeMillis();
        for (String source : selectedSources) {
            int active = toInt(activeSymbols.get(source));
            // 被动心跳诊断：基于 collector 写入的 monitor:source:last_seen:{source}，
            // 用于区分「源连不上（无心跳/心跳过期）」与「源在线但当前无该 symbol 行情」。
            long lastSeen = MonitoringUtils.toLong(
                    redisTemplate.opsForValue().get("monitor:source:last_seen:" + source));
            long ageMs = lastSeen > 0 ? Math.max(0L, now - lastSeen) : -1L;
            boolean stale = lastSeen <= 0 || ageMs > SOURCE_HEARTBEAT_STALE_MS;
            Map<String, Object> sourceConnectivity = new LinkedHashMap<>();
            sourceConnectivity.put("connected", active > 0);
            sourceConnectivity.put("activeSymbols", active);
            sourceConnectivity.put("lastSeenMs", lastSeen);
            sourceConnectivity.put("lastSeenAgeMs", ageMs);
            sourceConnectivity.put("stale", stale);
            connectivity.put(source, sourceConnectivity);
        }
        double selectedCoverage = selectedSources.isEmpty()
                ? 0.0d
                : Math.round(((double) connectedSources.size() / selectedSources.size()) * 10000.0d) / 10000.0d;
        payload.put("selectedSources", List.copyOf(selectedSources));
        payload.put("connectedSources", connectedSources);
        payload.put("selectedSourceConnectivity", connectivity);
        payload.put("selectedSourceCount", selectedSources.size());
        payload.put("connectedSourceCount", connectedSources.size());
        payload.put("selectedSourceCoverage", selectedCoverage);
        payload.put("qualityMode", "selectedSources");
    }

    private Map<String, Object> toMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() == null) {
                    continue;
                }
                result.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            return result;
        }
        if (value instanceof String str && !str.isBlank()) {
            try {
                Map<String, Object> parsed = MAPPER.readValue(str, STRING_OBJECT_MAP_TYPE);
                return parsed == null ? Map.of() : parsed;
            } catch (Exception e) {
                return Map.of();
            }
        }
        return Map.of();
    }

    private record DqManualOverrideRequest(
            String operator,
            String note,
            String ticketId,
            String exchange,
            List<String> suppressedSymbols,
            boolean forceLoadShedding,
            boolean pauseExchange,
            Long holdMs) {
    }

    private record DqManualReleaseRequest(
            String operator,
            String note,
            String ticketId) {
    }

    private record DqIncidentAckRequest(
            String operator,
            String note,
            String ticketId,
            Long holdMs) {
    }
}
