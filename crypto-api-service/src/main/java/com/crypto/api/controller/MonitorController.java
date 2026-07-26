package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.service.DqAutonomyMonitorService;
import com.crypto.api.service.DqIncidentMonitorService;
import com.crypto.api.service.LatencyMonitorService;
import com.crypto.api.service.ReleaseGateService;
import com.crypto.api.service.SourceHealthEvidenceService;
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
import java.util.List;
import java.util.Map;

/**
 * 统一监控接口。
 */
@RestController
@RequestMapping("/api/monitor")
public class MonitorController {

    private final RedisTemplate<String, Object> redisTemplate;
    private final DataFlowMonitorController dataFlowMonitorController;
    private final ClickHouseRepository clickHouseRepository;
    private final LatencyMonitorService latencyMonitorService;
    private final ReleaseGateService releaseGateService;
    private final DqIncidentMonitorService dqIncidentMonitorService;
    private final DqAutonomyMonitorService dqAutonomyMonitorService;
    private final SourceHealthEvidenceService sourceHealthEvidenceService;

    public MonitorController(RedisTemplate<String, Object> redisTemplate,
            DataFlowMonitorController dataFlowMonitorController,
            ClickHouseRepository clickHouseRepository,
            LatencyMonitorService latencyMonitorService,
            ReleaseGateService releaseGateService,
            DqIncidentMonitorService dqIncidentMonitorService,
            DqAutonomyMonitorService dqAutonomyMonitorService,
            SourceHealthEvidenceService sourceHealthEvidenceService) {
        this.redisTemplate = redisTemplate;
        this.dataFlowMonitorController = dataFlowMonitorController;
        this.clickHouseRepository = clickHouseRepository;
        this.latencyMonitorService = latencyMonitorService;
        this.releaseGateService = releaseGateService;
        this.dqIncidentMonitorService = dqIncidentMonitorService;
        this.dqAutonomyMonitorService = dqAutonomyMonitorService;
        this.sourceHealthEvidenceService = sourceHealthEvidenceService;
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
        return ApiResponse.success(sourceHealthEvidenceService.getSourceHealth(sources));
    }

    @GetMapping("/sources/trend")
    public ApiResponse<List<Map<String, Object>>> sourceTrend(@RequestParam(defaultValue = "120") int limit) {
        int safeLimit = Math.max(10, Math.min(limit, 500));
        List<Map<String, Object>> rows = clickHouseRepository.querySourceHealthMetrics(safeLimit);
        return ApiResponse.success(rows);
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
