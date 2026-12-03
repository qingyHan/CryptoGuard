package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.security.CurrentUserContext;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.service.DqAutonomyMonitorService;
import com.crypto.api.service.DqIncidentMonitorService;
import com.crypto.api.service.DataFlowMonitorService;
import com.crypto.api.service.LatencyMonitorService;
import com.crypto.api.service.AlertLatencyMetricsService;
import com.crypto.api.service.ReleaseGateService;
import com.crypto.api.service.SourceHealthEvidenceService;
import com.crypto.api.service.support.SchedulerCoordinatorMonitorService;
import com.crypto.common.constants.RedisKeys;
import com.crypto.common.monitoring.DqOutlierObservation;
import com.crypto.common.utils.MonitoringUtils;
import com.crypto.common.utils.SymbolUtils;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * 统一监控接口。
 */
@RestController
@RequestMapping("/api/monitor")
public class MonitorController {

    private final StringRedisTemplate redisTemplate;
    private final DataFlowMonitorService dataFlowMonitorService;
    private final ClickHouseRepository clickHouseRepository;
    private final LatencyMonitorService latencyMonitorService;
    private final ReleaseGateService releaseGateService;
    private final DqIncidentMonitorService dqIncidentMonitorService;
    private final DqAutonomyMonitorService dqAutonomyMonitorService;
    private final SourceHealthEvidenceService sourceHealthEvidenceService;
    private AlertLatencyMetricsService alertLatencyMetricsService;

    public MonitorController(StringRedisTemplate redisTemplate,
            DataFlowMonitorService dataFlowMonitorService,
            ClickHouseRepository clickHouseRepository,
            LatencyMonitorService latencyMonitorService,
            ReleaseGateService releaseGateService,
            DqIncidentMonitorService dqIncidentMonitorService,
            DqAutonomyMonitorService dqAutonomyMonitorService,
            SourceHealthEvidenceService sourceHealthEvidenceService) {
        this.redisTemplate = redisTemplate;
        this.dataFlowMonitorService = dataFlowMonitorService;
        this.clickHouseRepository = clickHouseRepository;
        this.latencyMonitorService = latencyMonitorService;
        this.releaseGateService = releaseGateService;
        this.dqIncidentMonitorService = dqIncidentMonitorService;
        this.dqAutonomyMonitorService = dqAutonomyMonitorService;
        this.sourceHealthEvidenceService = sourceHealthEvidenceService;
    }

    @Autowired(required = false)
    public void setAlertLatencyMetricsService(AlertLatencyMetricsService alertLatencyMetricsService) {
        this.alertLatencyMetricsService = alertLatencyMetricsService;
    }

    @GetMapping("/latency")
    public ApiResponse<Map<String, Object>> latency() {
        Map<String, Object> data = new HashMap<>();
        // 键不存在（采集端两分钟内无融合样本）时为未知，不能报成 0 ms。
        data.put("sourceToFusedP95Ms",
                MonitoringUtils.toNullableLong(redisTemplate.opsForValue().get("monitor:latency:source_to_fused:p95")));
        data.put("sourceToAlertP95Ms",
                alertLatencyMetricsService == null ? null : alertLatencyMetricsService.p95Millis());
        data.put("sourceToAlertSampleCount",
                alertLatencyMetricsService == null ? 0 : alertLatencyMetricsService.sampleCount());
        data.put("sourceToAlertScope", "api_instance_last_512_alerts");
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
        // 均分、缺失率和离群率各自需要有效观测。
        Double avgScore = averageDqScore();
        Double missingRate = sourceHealthEvidenceService.currentMissingRate();
        var outlierObservation = DqOutlierObservation.fromFields(redisTemplate.opsForHash()
                .multiGet(DqOutlierObservation.KEY, DqOutlierObservation.FIELDS));
        Double outlierRate = outlierObservation == null ? null : outlierObservation.rate();
        Double coverage = missingRate == null ? null : Math.max(0.0, Math.min(1.0, 1.0 - missingRate));
        data.put("measured", avgScore != null);
        data.put("avgScore", avgScore);
        data.put("missingRate", missingRate);
        data.put("outlierRate", outlierRate);
        data.put("coverage", coverage);
        data.put("timestamp", System.currentTimeMillis());
        return ApiResponse.success(data);
    }

    private Double averageDqScore() {
        Map<Object, Object> scores = redisTemplate.opsForHash().entries(RedisKeys.DQ_AVG_SCORE);
        if (scores == null || scores.isEmpty()) {
            return null;
        }
        java.util.OptionalDouble average = scores.values().stream()
                .map(MonitoringUtils::toNullableDouble)
                .filter(java.util.Objects::nonNull)
                .mapToDouble(Double::doubleValue)
                .average();
        return average.isPresent() ? average.getAsDouble() : null;
    }

    @GetMapping("/dq/trend")
    public ApiResponse<List<Map<String, Object>>> dqTrend(@RequestParam(defaultValue = "120") int limit) {
        int safeLimit = Math.max(10, Math.min(limit, 500));
        List<Map<String, Object>> rows = clickHouseRepository.queryDqMetrics(safeLimit);
        return ApiResponse.success(rows);
    }

    /**
     * 跨源可疑事件视图：CrossSourceValidator 交叉证伪产出的公开只读入口。
     * 数据稀疏是常态（5s 窗口内 ≥2 源且偏离 ≥3σ 才产事件），空结果不是异常。
     */
    @GetMapping("/dq/suspect")
    public ApiResponse<Map<String, Object>> dqSuspect(
            @RequestParam(required = false) String symbol,
            @RequestParam(required = false) String source,
            @RequestParam(defaultValue = "0") double minSigma,
            @RequestParam(defaultValue = "24") int recentHours,
            @RequestParam(defaultValue = "120") int limit) {
        String effectiveSymbol = normalizeNullableSymbol(symbol);
        String effectiveSource = normalizeNullableText(source);
        double effectiveMinSigma = Double.isFinite(minSigma)
                ? Math.max(0.0, Math.min(minSigma, 100.0))
                : 0.0;
        int effectiveRecentHours = Math.max(1, Math.min(recentHours, 168));
        int effectiveLimit = Math.max(10, Math.min(limit, 500));

        Map<String, Object> data = new HashMap<>();
        data.put("symbol", effectiveSymbol);
        data.put("source", effectiveSource);
        data.put("minSigma", effectiveMinSigma);
        data.put("recentHours", effectiveRecentHours);
        data.put("limit", effectiveLimit);
        data.put("summary", clickHouseRepository.querySuspectSummary(
                effectiveSymbol, effectiveSource, effectiveMinSigma, effectiveRecentHours));
        data.put("bySource", clickHouseRepository.querySuspectSourceSummary(
                effectiveSymbol, effectiveMinSigma, effectiveRecentHours, 10));
        data.put("items", clickHouseRepository.querySuspectEvents(
                effectiveSymbol, effectiveSource, effectiveMinSigma, effectiveRecentHours, effectiveLimit));
        return ApiResponse.success(data);
    }

    private static String normalizeNullableSymbol(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            return null;
        }
        return SymbolUtils.normalizeSymbol(symbol);
    }

    private static String normalizeNullableText(String value) {
        return value == null || value.isBlank() ? null : value.trim();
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
            @Valid @RequestBody DqManualOverrideRequest request) {
        DqIncidentMonitorService.DqManualOverrideSnapshot snapshot = dqIncidentMonitorService.applyManualOverride(
                new DqIncidentMonitorService.DqManualOverrideCommand(
                        authenticatedOperator(),
                        request.note(),
                        request.ticketId(),
                        request.exchange(),
                        request.suppressedSymbols() == null ? List.of() : request.suppressedSymbols(),
                        request.forceLoadShedding(),
                        request.pauseExchange(),
                        request.holdMs() == null ? 0L : request.holdMs()));
        return ApiResponse.success("DQ manual override applied", snapshot);
    }

    @PostMapping("/dq/remediation/manual/release")
    public ApiResponse<DqIncidentMonitorService.DqManualOverrideSnapshot> releaseDqManualOverride(
            @Valid @RequestBody DqManualReleaseRequest request) {
        DqIncidentMonitorService.DqManualOverrideSnapshot snapshot = dqIncidentMonitorService.releaseManualOverride(
                new DqIncidentMonitorService.DqManualReleaseCommand(
                        authenticatedOperator(),
                        request.note(),
                        request.ticketId()));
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
            @Valid @RequestBody DqIncidentAckRequest request) {
        DqIncidentMonitorService.DqIncidentAcknowledgement acknowledgement = dqIncidentMonitorService.acknowledgeIncident(
                new DqIncidentMonitorService.DqIncidentAckCommand(
                        authenticatedOperator(),
                        request.note(),
                        request.ticketId(),
                        request.holdMs() == null ? 0L : request.holdMs()));
        return ApiResponse.success("DQ incident acknowledged", acknowledgement);
    }

    @GetMapping("/pipeline")
    public ApiResponse<Map<String, Object>> pipeline() {
        return ApiResponse.success(dataFlowMonitorService.getDataFlowOverview());
    }

    @GetMapping("/scheduler")
    public ApiResponse<SchedulerCoordinatorMonitorService.CoordinatorHealthSnapshot> scheduler() {
        return ApiResponse.success(dataFlowMonitorService.getSchedulerStats());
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

    /**
     * DQ 写操作的操作人取自认证主体，请求体不再携带 operator；
     * 原因必填，人工接管必须带工单。
     */
    private static String authenticatedOperator() {
        String operator = CurrentUserContext.usernameOrDefault(null);
        if (operator == null) {
            throw new IllegalStateException("DQ write requires an authenticated operator");
        }
        return operator;
    }

    record DqManualOverrideRequest(
            @NotBlank @Size(max = 200) String note,
            @NotBlank @Size(max = 64) String ticketId,
            @Size(max = 32) String exchange,
            @Size(max = 50) List<@NotBlank @Size(max = 32) String> suppressedSymbols,
            boolean forceLoadShedding,
            boolean pauseExchange,
            @Positive Long holdMs) {

        @AssertTrue(message = "pauseExchange requires exchange")
        boolean isExchangeGivenWhenPausing() {
            return !pauseExchange || (exchange != null && !exchange.isBlank());
        }

        @AssertTrue(message = "manual override must pause an exchange, shed load or suppress at least one symbol")
        boolean isActionSpecified() {
            return pauseExchange || forceLoadShedding || (suppressedSymbols != null && !suppressedSymbols.isEmpty());
        }
    }

    record DqManualReleaseRequest(
            @NotBlank @Size(max = 200) String note,
            @Size(max = 64) String ticketId) {
    }

    record DqIncidentAckRequest(
            @NotBlank @Size(max = 200) String note,
            @Size(max = 64) String ticketId,
            @Positive Long holdMs) {
    }
}
