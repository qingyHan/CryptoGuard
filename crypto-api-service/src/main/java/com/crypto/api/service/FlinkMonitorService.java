package com.crypto.api.service;

import com.crypto.common.utils.MonitoringUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;

import java.util.*;

/**
 * Flink 作业监控服务。
 * <p>
 * 封装与 Flink JobManager REST API 的交互逻辑，
 * 从 {@code DataFlowMonitorController} 中提取以遵循单一职责原则。
 * </p>
 */
@Slf4j
@Service
public class FlinkMonitorService {

    private static final ParameterizedTypeReference<Map<String, Object>> FLINK_MAP_RESPONSE_TYPE =
            new ParameterizedTypeReference<>() {
            };
    private static final String DEFAULT_REQUIRED_JOBS =
            "Kline Aggregation Job,Feature Snapshot Job,Trade Ingest Job,DWD ETL Job";
    private static final String ARBITRAGE_JOB_NAME = "Cross-Exchange Arbitrage Job";
    private static final String DEPTH_LIQUIDITY_JOB_NAME = "Depth Liquidity Job";
    private final RestTemplate flinkRestTemplate;

    @Value("${crypto.monitor.flink.required-jobs:" + DEFAULT_REQUIRED_JOBS + "}")
    private String requiredJobsConfig = DEFAULT_REQUIRED_JOBS;

    /** JobManager REST 地址；Windows 受限运行模式使用宿主机 18081 端口。 */
    @Value("${crypto.monitor.flink.base-url:http://flink-jobmanager:8081}")
    private String flinkBaseUrl = "http://flink-jobmanager:8081";

    @Value("${crypto.monitor.flink.include-arbitrage-job:false}")
    private boolean includeArbitrageJob = false;

    @Value("${crypto.monitor.flink.include-depth-liquidity-job:false}")
    private boolean includeDepthLiquidityJob = false;

    public FlinkMonitorService(@Qualifier("flinkRestTemplate") RestTemplate flinkRestTemplate) {
        this.flinkRestTemplate = flinkRestTemplate;
    }

    /**
     * 获取 Flink 所有作业的综合统计信息。
     */
    public Map<String, Object> getJobStats() {
        Map<String, Object> stats = new HashMap<>();
        Set<String> requiredJobNames = getRequiredJobNames();

        try {
            String status = "STARTING";
            Integer runningTasks = null;
            boolean completeJobInventory = false;
            int parallelism = 0;
            Long checkpointCount = null;
            long lastCheckpointTime = 0L;
            String jobId = null;
            List<Map<String, Object>> jobList = new ArrayList<>();
            Map<String, Integer> activeJobNameCount = new HashMap<>();
            Set<String> runningRequiredJobs = new HashSet<>();
            Map<String, String> runningRequiredJobIds = new LinkedHashMap<>();
            Map<String, Long> requiredJobCheckpointCounts = new LinkedHashMap<>();
            Map<String, Long> requiredJobLastCheckpointTimes = new LinkedHashMap<>();
            int runningJobCount = 0;
            int restartingJobCount = 0;
            int failedJobCount = 0;
            boolean hasDuplicateActiveJobs = false;

            try {
                ResponseEntity<Map<String, Object>> response = getFlinkMap(flinkBaseUrl + "/jobs/overview");
                Map<String, Object> body = response.getBody();
                if (response.getStatusCode().is2xxSuccessful() && body != null) {
                    completeJobInventory = body.get("jobs") instanceof List<?>;
                    List<?> jobs = body.get("jobs") instanceof List<?> list ? list : List.of();
                    runningTasks = completeJobInventory ? 0 : null;

                    if (!jobs.isEmpty()) {
                        Map<?, ?> targetJob = jobs.get(0) instanceof Map<?, ?> firstJob ? firstJob : Map.of();

                        Set<String> observedJobIds = new HashSet<>();
                        for (Object jobObj : jobs) {
                            if (!(jobObj instanceof Map<?, ?> job)) {
                                completeJobInventory = false;
                                continue;
                            }
                            Object stateObj = job.get("state");
                            Object nameObj = job.get("name");
                            String state = String.valueOf(stateObj == null ? "UNKNOWN" : stateObj);
                            String name = String.valueOf(nameObj == null ? "Unknown Job" : nameObj);
                            Object currentJobIdObj = job.get("jid") != null ? job.get("jid") : job.get("id");
                            String currentJobId = currentJobIdObj == null ? null : currentJobIdObj.toString();
                            if (!(stateObj instanceof String) || !isKnownJobState(state)
                                    || !(nameObj instanceof String) || name.isBlank()
                                    || !(currentJobIdObj instanceof String) || currentJobId.isBlank()
                                    || !observedJobIds.add(currentJobId)) {
                                completeJobInventory = false;
                            }

                            Long currentDuration = nonNegativeInteger(job.get("duration"));
                            Long reportedTasks = job.get("tasks") instanceof Map<?, ?> tasks
                                    ? nonNegativeInteger(tasks.get("running")) : null;
                            Integer jobRunningTasks = reportedTasks != null && reportedTasks <= Integer.MAX_VALUE
                                    ? reportedTasks.intValue() : null;
                            if (runningTasks != null && jobRunningTasks != null
                                    && jobRunningTasks <= Integer.MAX_VALUE - runningTasks) {
                                runningTasks += jobRunningTasks;
                            } else {
                                runningTasks = null;
                            }

                            if (isRunningState(state)) {
                                runningJobCount++;
                                String requiredName = matchRequiredJobName(name, requiredJobNames);
                                if (requiredName != null) {
                                    runningRequiredJobs.add(requiredName);
                                    if (currentJobId != null && !currentJobId.isBlank()) {
                                        runningRequiredJobIds.put(requiredName, currentJobId);
                                    }
                                }
                            }
                            if ("RESTARTING".equalsIgnoreCase(state)) restartingJobCount++;
                            if ("FAILED".equalsIgnoreCase(state)) failedJobCount++;
                            if (isActiveFlinkState(state)) {
                                activeJobNameCount.merge(name, 1, Integer::sum);
                            }

                            Map<String, Object> item = new HashMap<>();
                            if (currentJobId != null && !currentJobId.isBlank()) {
                                item.put("jobId", currentJobId);
                            }
                            item.put("name", name);
                            item.put("status", state);
                            item.put("uptime", currentDuration == null
                                    ? null : MonitoringUtils.formatDuration(currentDuration));
                            item.put("runningTasks", jobRunningTasks);
                            if (isActiveFlinkState(state)) {
                                jobList.add(item);
                            }

                            if (isRunningState(state)) targetJob = job;
                        }

                        String jobState = (String) targetJob.get("state");
                        jobId = (String) (targetJob.get("jid") != null ? targetJob.get("jid") : targetJob.get("id"));

                        boolean allRequiredRunning = runningRequiredJobs.containsAll(requiredJobNames);
                        hasDuplicateActiveJobs = activeJobNameCount.values().stream().anyMatch(count -> count > 1);

                        if (allRequiredRunning && !hasDuplicateActiveJobs && restartingJobCount == 0) {
                            status = "RUNNING";
                        } else if (failedJobCount > 0) {
                            status = "FAILED";
                        } else if ("CANCELED".equalsIgnoreCase(jobState)) {
                            status = "STOPPED";
                        } else if (runningJobCount > 0) {
                            status = "DEGRADED";
                        } else {
                            status = jobState != null ? jobState : "STARTING";
                        }

                        if (completeJobInventory) {
                            stats.put("activeJobNameCount", activeJobNameCount);
                        }
                    }
                } else {
                    status = "DISCONNECTED";
                }
            } catch (Exception flinkEx) {
                log.warn("无法连接Flink REST API: {}", flinkEx.getMessage());
                status = "DISCONNECTED";
            }

            if (jobId != null && !"DISCONNECTED".equals(status)) {
                parallelism = fetchParallelism(jobId);
            }
            if (!"DISCONNECTED".equals(status) && !runningRequiredJobIds.isEmpty()) {
                long oldestCheckpointTime = Long.MAX_VALUE;
                boolean allCheckpointTimesKnown = runningRequiredJobIds.keySet().containsAll(requiredJobNames);

                for (Map.Entry<String, String> entry : runningRequiredJobIds.entrySet()) {
                    CheckpointStats checkpoint = fetchCheckpointStats(entry.getValue());
                    if (checkpoint.completed() != null) {
                        requiredJobCheckpointCounts.put(entry.getKey(), checkpoint.completed());
                    }
                    requiredJobLastCheckpointTimes.put(entry.getKey(), checkpoint.lastCompletedAt());
                    if (checkpoint.lastCompletedAt() != null) {
                        oldestCheckpointTime = Math.min(oldestCheckpointTime, checkpoint.lastCompletedAt());
                    } else {
                        allCheckpointTimesKnown = false;
                    }
                }

                if (requiredJobCheckpointCounts.size() == requiredJobNames.size()) {
                    checkpointCount = Collections.min(requiredJobCheckpointCounts.values());
                }
                lastCheckpointTime = allCheckpointTimesKnown && oldestCheckpointTime != Long.MAX_VALUE
                        ? oldestCheckpointTime
                        : 0L;
            }
            // 注意：parallelism 为 0 表示 Flink 断连或未获取到真实值，前端应显示"未知"而非硬编码默认值。
            // 历史版本中此处有 if (parallelism <= 0) parallelism = 4; 的魔法默认值，
            // 已删除：Flink 断连时返回虚假并行度会误导运维对集群健康状态的判断。

            stats.put("checkpointCount", checkpointCount);
            stats.put("checkpointCountStatus", checkpointCount != null ? "OBSERVED" : "UNKNOWN");
            // 作业状态与检查点证据独立；未知时间不补为本次查询时间。
            stats.put("lastCheckpointTime", lastCheckpointTime > 0 ? lastCheckpointTime : null);
            stats.put("checkpointTimeStatus", lastCheckpointTime > 0 ? "OBSERVED" : "UNKNOWN");
            stats.put("parallelism", parallelism > 0 ? parallelism : null);
            stats.put("status", status);
            boolean jobCountsKnown = completeJobInventory && !"DISCONNECTED".equals(status);
            stats.put("runningTasks", jobCountsKnown ? runningTasks : null);
            stats.put("requiredJobs", requiredJobNames);
            stats.put("runningRequiredJobs", runningRequiredJobs);
            stats.put("requiredJobCheckpointCounts", requiredJobCheckpointCounts);
            stats.put("requiredJobLastCheckpointTimes", requiredJobLastCheckpointTimes);
            stats.put("hasDuplicateActiveJobs", hasDuplicateActiveJobs);
            stats.put("runningJobCount", jobCountsKnown ? runningJobCount : null);
            stats.put("restartingJobCount", jobCountsKnown ? restartingJobCount : null);
            stats.put("failedJobCount", jobCountsKnown ? failedJobCount : null);
            stats.put("jobs", jobList);

        } catch (Exception e) {
            log.error("获取Flink作业统计信息失败：{}", e.getMessage(), e);
            stats.put("status", "ERROR");
            stats.put("checkpointCountStatus", "UNKNOWN");
            stats.put("jobs", List.of());
            stats.put("error", "Flink 作业统计获取失败");
        }
        return stats;
    }

    // ── Private helpers ──────────────────────────────────────────────

    private int fetchParallelism(String jobId) {
        try {
            String url = flinkBaseUrl + "/jobs/" + jobId + "/config";
            ResponseEntity<Map<String, Object>> response = getFlinkMap(url);
            Map<String, Object> body = response.getBody();
            if (!response.getStatusCode().is2xxSuccessful() || body == null) return 0;
            Object direct = body.get("job-parallelism");
            if (direct instanceof Number number) return number.intValue();
            Object execConfigObj = body.get("execution-config");
            if (execConfigObj instanceof Map<?, ?> execConfig) {
                Object parallelismObj = execConfig.get("parallelism");
                if (parallelismObj instanceof Number number) return number.intValue();
                try { return Integer.parseInt(String.valueOf(parallelismObj)); } catch (Exception ignore) { return 0; }
            }
        } catch (Exception ex) {
            log.warn("获取Flink并行度失败: {}", ex.getMessage());
        }
        return 0;
    }

    private CheckpointStats fetchCheckpointStats(String jobId) {
        try {
            ResponseEntity<Map<String, Object>> response = getFlinkMap(flinkBaseUrl + "/jobs/" + jobId + "/checkpoints");
            if (!response.getStatusCode().is2xxSuccessful()) {
                log.warn("读取 Flink 检查点失败，jobId={}，HTTP {}", jobId, response.getStatusCode().value());
                return CheckpointStats.UNKNOWN;
            }

            Map<String, Object> body = response.getBody();
            Long completed = body != null && body.get("counts") instanceof Map<?, ?> counts
                    ? checkpointCount(counts.get("completed"))
                    : null;
            if (completed == null) {
                log.warn("Flink 检查点计数缺失或无效，jobId={}", jobId);
                return CheckpointStats.UNKNOWN;
            }

            Long lastCompletedAt = null;
            if (completed > 0 && body.get("latest") instanceof Map<?, ?> latest
                    && latest.get("completed") instanceof Map<?, ?> latestCompleted) {
                lastCompletedAt = checkpointTime(latestCompleted.get("latest_ack_timestamp"),
                        System.currentTimeMillis());
            }
            return new CheckpointStats(completed, lastCompletedAt);
        } catch (RestClientResponseException ex) {
            log.warn("读取 Flink 检查点失败，jobId={}，HTTP {}", jobId, ex.getStatusCode().value());
        } catch (RestClientException ex) {
            log.warn("读取 Flink 检查点失败，jobId={}，异常={}", jobId, ex.getClass().getSimpleName());
        }
        return CheckpointStats.UNKNOWN;
    }

    static Long checkpointCount(Object value) {
        return nonNegativeInteger(value);
    }

    private static Long nonNegativeInteger(Object value) {
        Long number = value instanceof Number ? MonitoringUtils.toNullableLong(value) : null;
        return number != null && number >= 0L ? number : null;
    }

    static Long checkpointTime(Object value, long now) {
        Long timestamp = checkpointCount(value);
        return timestamp != null && timestamp > 0L && timestamp <= now ? timestamp : null;
    }

    private record CheckpointStats(Long completed, Long lastCompletedAt) {
        private static final CheckpointStats UNKNOWN = new CheckpointStats(null, null);
    }

    private ResponseEntity<Map<String, Object>> getFlinkMap(String url) {
        return flinkRestTemplate.exchange(url, HttpMethod.GET, null, FLINK_MAP_RESPONSE_TYPE);
    }

    private String matchRequiredJobName(String actualJobName, Set<String> requiredJobNames) {
        if (actualJobName == null || actualJobName.isBlank()) {
            return null;
        }
        for (String requiredName : requiredJobNames) {
            if (actualJobName.startsWith(requiredName)) {
                return requiredName;
            }
        }
        return null;
    }

    private Set<String> getRequiredJobNames() {
        LinkedHashSet<String> requiredJobNames = new LinkedHashSet<>();
        String config = requiredJobsConfig == null ? "" : requiredJobsConfig;
        for (String candidate : config.split(",")) {
            String jobName = candidate.trim();
            if (!jobName.isEmpty()) {
                requiredJobNames.add(jobName);
            }
        }
        if (requiredJobNames.isEmpty()) {
            requiredJobNames.addAll(List.of(DEFAULT_REQUIRED_JOBS.split(",")));
        }
        if (includeArbitrageJob) {
            requiredJobNames.add(ARBITRAGE_JOB_NAME);
        }
        if (includeDepthLiquidityJob) {
            requiredJobNames.add(DEPTH_LIQUIDITY_JOB_NAME);
        }
        return Set.copyOf(requiredJobNames);
    }

    private boolean isRunningState(String state) {
        return "RUNNING".equalsIgnoreCase(state);
    }

    private boolean isKnownJobState(String state) {
        return isActiveFlinkState(state) || switch (state.toUpperCase(Locale.ROOT)) {
            case "CANCELED", "FAILED", "FINISHED", "SUSPENDED" -> true;
            default -> false;
        };
    }

    private boolean isActiveFlinkState(String state) {
        if (state == null || state.isBlank()) return false;
        return switch (state.toUpperCase(Locale.ROOT)) {
            case "RUNNING", "RESTARTING", "CREATED", "INITIALIZING", "DEPLOYING",
                 "RECONCILING", "CANCELLING", "FAILING" -> true;
            default -> false;
        };
    }
}
