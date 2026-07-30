package com.crypto.api.controller;

import com.crypto.api.service.DataFlowMonitorService;
import com.crypto.api.service.support.SchedulerCoordinatorMonitorService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** HTTP adapter for data-flow monitoring and metric ingestion. */
@RestController
@RequestMapping("/api/monitor")
public class DataFlowMonitorController {

    private final DataFlowMonitorService monitorService;

    public DataFlowMonitorController(DataFlowMonitorService monitorService) {
        this.monitorService = monitorService;
    }

    @GetMapping("/kafka/stats")
    public Map<String, Object> getKafkaStats() {
        return monitorService.getKafkaStats();
    }

    @GetMapping("/flink/jobs")
    public Map<String, Object> getFlinkJobStats() {
        return monitorService.getFlinkJobStats();
    }

    @GetMapping("/clickhouse/stats")
    public Map<String, Object> getClickHouseStats() {
        return monitorService.getClickHouseStats();
    }

    @GetMapping("/redis/stats")
    public Map<String, Object> getRedisStats() {
        return monitorService.getRedisStats();
    }

    @GetMapping("/scheduler/stats")
    public SchedulerCoordinatorMonitorService.CoordinatorHealthSnapshot getSchedulerStats() {
        return monitorService.getSchedulerStats();
    }

    @GetMapping("/overview")
    public Map<String, Object> getDataFlowOverview() {
        return monitorService.getDataFlowOverview();
    }

    @GetMapping("/throughput")
    public Map<String, Object> getThroughputData() {
        return monitorService.getThroughputData();
    }

    @PostMapping("/update")
    public Map<String, Object> updateMonitorStats(@RequestBody Map<String, Object> stats) {
        return monitorService.updateMonitorStats(stats);
    }
}
