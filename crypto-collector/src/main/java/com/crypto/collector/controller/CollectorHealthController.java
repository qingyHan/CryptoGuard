package com.crypto.collector.controller;

import com.crypto.collector.service.CollectorReadiness;
import com.crypto.collector.service.DataCollectorService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;

/**
 * 数据采集器健康检查控制器
 * <p>
 * 提供采集器状态监控和健康检查接口
 */
@Slf4j
@RestController
@RequestMapping("/collector")
public class CollectorHealthController {

    private final DataCollectorService dataCollectorService;

    public CollectorHealthController(DataCollectorService dataCollectorService) {
        this.dataCollectorService = dataCollectorService;
    }

    /**
     * 健康检查端点
     * GET /collector/health
     */
    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, Object> health = new HashMap<>();
        Map<String, Object> status = dataCollectorService.getConnectionStatus();

        int totalConnections = (Integer) status.getOrDefault("totalConnections", 0);
        long messagesProcessed = ((Number) status.getOrDefault("messagesProcessed", 0L)).longValue();
        boolean runtimeActive = Boolean.TRUE.equals(status.get("collectorRuntimeActive"));
        boolean leadershipEnabled = Boolean.TRUE.equals(status.get("leadershipEnabled"));
        String leadershipStatus = String.valueOf(status.getOrDefault("leadershipStatus", "UNKNOWN"));

        String healthStatus;
        if (runtimeActive && totalConnections > 0) {
            healthStatus = "UP";
        } else if (runtimeActive) {
            healthStatus = "DEGRADED";
        } else if (leadershipEnabled && "STANDBY".equalsIgnoreCase(leadershipStatus)) {
            healthStatus = "UP_STANDBY";
        } else if ("STARTING".equalsIgnoreCase(leadershipStatus)) {
            healthStatus = "STARTING";
        } else {
            healthStatus = "DOWN";
        }

        health.put("status", healthStatus);
        health.put("connections", totalConnections);
        health.put("messagesProcessed", messagesProcessed);
        health.put("leadershipStatus", leadershipStatus);
        health.put("collectorRole", status.getOrDefault("collectorRole", leadershipStatus));
        health.put("timestamp", System.currentTimeMillis());

        return health;
    }

    /**
     * 就绪探针：采集真正落到 Kafka 时返回 200，否则 503（判定见 {@link CollectorReadiness}）。
     * GET /collector/ready
     */
    @GetMapping("/ready")
    public ResponseEntity<Map<String, Object>> ready() {
        Map<String, Object> status = dataCollectorService.getConnectionStatus();
        long now = System.currentTimeMillis();
        CollectorReadiness.Result result = CollectorReadiness.evaluate(
                status, String.valueOf(status.getOrDefault("leadershipInstanceId", "")), now);
        Map<String, Object> body = new HashMap<>();
        body.put("ready", result.ready());
        body.put("reason", result.reason());
        body.put("leadershipStatus", status.getOrDefault("leadershipStatus", "UNKNOWN"));
        body.put("lastKafkaAckAt", status.getOrDefault("lastKafkaAckAt", 0L));
        body.put("timestamp", now);
        return ResponseEntity.status(result.ready() ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE).body(body);
    }

    /**
     * 获取连接状态详情
     * GET /collector/status
     */
    @GetMapping("/status")
    public Map<String, Object> getStatus() {
        return dataCollectorService.getConnectionStatus();
    }
}

