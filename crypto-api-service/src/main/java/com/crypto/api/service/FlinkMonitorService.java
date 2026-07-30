package com.crypto.api.service;

import com.crypto.api.service.support.RedisScanSupport;
import com.crypto.common.constants.RedisKeys;
import com.crypto.common.utils.MonitoringUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.*;

/**
 * Flink 作业监控服务。
 * <p>
 * 封装与 Flink JobManager REST API 的交互逻辑，
 * 从 {@code DataFlowMonitorController} 中提取以遵循单一职责原则。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@Service
@SuppressWarnings("null")
public class FlinkMonitorService {

    private static final String FLINK_JOBS_URL = "http://flink-jobmanager:8081/jobs/overview";
    private static final String FLINK_JOB_CONFIG_URL_TEMPLATE = "http://flink-jobmanager:8081/jobs/%s/config";
    private static final String FLINK_CHECKPOINT_URL_TEMPLATE = "http://flink-jobmanager:8081/jobs/%s/checkpoints";
    private static final ParameterizedTypeReference<Map<String, Object>> FLINK_MAP_RESPONSE_TYPE =
            new ParameterizedTypeReference<>() {
            };
    private static final String DEFAULT_REQUIRED_JOBS =
            "Kline Aggregation Job,Feature Snapshot Job,Trade Ingest Job,DWD ETL Job";
    private static final String ARBITRAGE_JOB_NAME = "Cross-Exchange Arbitrage Job";
    private static final String DEPTH_LIQUIDITY_JOB_NAME = "Depth Liquidity Job";
    private static final long SUBTASK_METRIC_FRESHNESS_MS = 120_000L;
    private static final int MAX_SCANNED_SUBTASKS = 1_024;

    private final RestTemplate flinkRestTemplate;
    private final StringRedisTemplate redisTemplate;

    @Value("${crypto.monitor.flink.required-jobs:" + DEFAULT_REQUIRED_JOBS + "}")
    private String requiredJobsConfig = DEFAULT_REQUIRED_JOBS;

    @Value("${crypto.monitor.flink.include-arbitrage-job:false}")
    private boolean includeArbitrageJob = false;

    @Value("${crypto.monitor.flink.include-depth-liquidity-job:false}")
    private boolean includeDepthLiquidityJob = false;

    public FlinkMonitorService(
            @Qualifier("flinkRestTemplate") RestTemplate flinkRestTemplate,
            StringRedisTemplate redisTemplate) {
        this.flinkRestTemplate = flinkRestTemplate;
        this.redisTemplate = redisTemplate;
    }

    /**
     * 获取 Flink 所有作业的综合统计信息。
     */
    public Map<String, Object> getJobStats() {
        Map<String, Object> stats = new HashMap<>();
        Set<String> requiredJobNames = getRequiredJobNames();

        try {
            String status = "STARTING";
            FlinkRedisMetrics redisMetrics = readFlinkRedisMetrics(System.currentTimeMillis());
            long processed = redisMetrics.recordsProcessed();
            double rps = redisMetrics.recordsPerSecond();
            int runningTasks = 0;
            int parallelism = 0;
            long checkpointCount = 0L;
            long lastCheckpointTime = 0L;
            String jobName = "Kline Aggregation Job";
            long duration = 0L;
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
                ResponseEntity<Map<String, Object>> response = getFlinkMap(FLINK_JOBS_URL);
                Map<String, Object> body = response.getBody();
                if (response.getStatusCode().is2xxSuccessful() && body != null) {
                    List<?> jobs = body.get("jobs") instanceof List<?> list ? list : List.of();

                    if (jobs != null && !jobs.isEmpty()) {
                        Map<?, ?> targetJob = jobs.get(0) instanceof Map<?, ?> firstJob ? firstJob : Map.of();

                        for (Object jobObj : jobs) {
                            if (!(jobObj instanceof Map<?, ?> job)) {
                                continue;
                            }
                            Object stateObj = job.get("state");
                            Object nameObj = job.get("name");
                            String state = String.valueOf(stateObj == null ? "UNKNOWN" : stateObj);
                            String name = String.valueOf(nameObj == null ? "Unknown Job" : nameObj);
                            Object currentJobIdObj = job.get("jid") != null ? job.get("jid") : job.get("id");
                            String currentJobId = currentJobIdObj == null ? null : currentJobIdObj.toString();
                            long currentDuration = MonitoringUtils.toLong(job.get("duration"));
                            int jobRunningTasks = 0;
                            if (job.get("tasks") instanceof Map<?, ?> tasks) {
                                jobRunningTasks = (int) MonitoringUtils.toLong(tasks.get("running"));
                            }
                            runningTasks += jobRunningTasks;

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
                            item.put("uptime", MonitoringUtils.formatDuration(currentDuration));
                            item.put("runningTasks", jobRunningTasks);
                            item.put("recordsProcessed", processed);
                            item.put("recordsPerSecond", rps);
                            item.put("throughput", rps);
                            item.put("totalProcessed", processed);
                            if (isActiveFlinkState(state)) {
                                jobList.add(item);
                            }

                            if (isRunningState(state)) targetJob = job;
                        }

                        String jobState = (String) targetJob.get("state");
                        jobId = (String) (targetJob.get("jid") != null ? targetJob.get("jid") : targetJob.get("id"));
                        Object targetJobName = targetJob.get("name");
                        jobName = targetJobName == null ? "Kline Aggregation Job" : String.valueOf(targetJobName);
                        duration = MonitoringUtils.toLong(targetJob.get("duration"));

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

                        stats.put("runningJobCount", runningJobCount);
                        stats.put("restartingJobCount", restartingJobCount);
                        stats.put("failedJobCount", failedJobCount);
                        stats.put("hasDuplicateActiveJobs", hasDuplicateActiveJobs);
                        stats.put("activeJobNameCount", activeJobNameCount);
                    }
                }
            } catch (Exception flinkEx) {
                log.warn("无法连接Flink REST API: {}", flinkEx.getMessage());
                status = "DISCONNECTED";
            }

            if (jobId != null && !"DISCONNECTED".equals(status)) {
                parallelism = fetchParallelism(jobId);
            }
            if (!"DISCONNECTED".equals(status) && !runningRequiredJobIds.isEmpty()) {
                long minCheckpointCount = Long.MAX_VALUE;
                long oldestCheckpointTime = Long.MAX_VALUE;
                boolean allCheckpointTimesKnown = true;

                for (Map.Entry<String, String> entry : runningRequiredJobIds.entrySet()) {
                    Map<String, Object> ckStats = fetchCheckpointStats(entry.getValue());
                    long jobCheckpointCount = MonitoringUtils.toLong(ckStats.get("checkpointCount"));
                    long jobLastCheckpointTime = MonitoringUtils.toLong(ckStats.get("lastCheckpointTime"));
                    requiredJobCheckpointCounts.put(entry.getKey(), jobCheckpointCount);
                    requiredJobLastCheckpointTimes.put(entry.getKey(), jobLastCheckpointTime);
                    minCheckpointCount = Math.min(minCheckpointCount, jobCheckpointCount);
                    if (jobLastCheckpointTime > 0L) {
                        oldestCheckpointTime = Math.min(oldestCheckpointTime, jobLastCheckpointTime);
                    } else {
                        allCheckpointTimesKnown = false;
                    }
                }

                checkpointCount = minCheckpointCount == Long.MAX_VALUE ? 0L : minCheckpointCount;
                lastCheckpointTime = allCheckpointTimesKnown && oldestCheckpointTime != Long.MAX_VALUE
                        ? oldestCheckpointTime
                        : 0L;
            } else if (jobId != null && !"DISCONNECTED".equals(status)) {
                Map<String, Object> ckStats = fetchCheckpointStats(jobId);
                checkpointCount = MonitoringUtils.toLong(ckStats.get("checkpointCount"));
                lastCheckpointTime = MonitoringUtils.toLong(ckStats.get("lastCheckpointTime"));
            }
            // 注意：parallelism 为 0 表示 Flink 断连或未获取到真实值，前端应显示"未知"而非硬编码默认值。
            // 历史版本中此处有 if (parallelism <= 0) parallelism = 4; 的魔法默认值，
            // 已删除：Flink 断连时返回虚假并行度会误导运维对集群健康状态的判断。

            stats.put("recordsProcessed", processed);
            stats.put("recordsPerSecond", rps);
            stats.put("metricActiveSubtasks", redisMetrics.activeSubtasks());
            stats.put("lastMetricUpdate", redisMetrics.lastUpdateTime());
            stats.put("checkpointCount", checkpointCount);
            stats.put("lastCheckpointTime", lastCheckpointTime > 0 ? lastCheckpointTime : System.currentTimeMillis());
            stats.put("parallelism", parallelism > 0 ? parallelism : null);
            stats.put("status", status);
            stats.put("runningTasks", runningTasks);
            stats.put("requiredJobs", requiredJobNames);
            stats.put("runningRequiredJobs", runningRequiredJobs);
            stats.put("requiredJobCheckpointCounts", requiredJobCheckpointCounts);
            stats.put("requiredJobLastCheckpointTimes", requiredJobLastCheckpointTimes);
            stats.put("hasDuplicateActiveJobs", hasDuplicateActiveJobs);
            stats.put("runningJobCount", runningJobCount);
            stats.put("restartingJobCount", restartingJobCount);
            stats.put("failedJobCount", failedJobCount);
            if (jobList.isEmpty()) {
                Map<String, Object> job = new HashMap<>();
                if (jobId != null) job.put("jobId", jobId);
                job.put("name", jobName);
                job.put("status", status);
                job.put("uptime", MonitoringUtils.formatDuration(duration));
                job.put("recordsProcessed", processed);
                job.put("recordsPerSecond", rps);
                job.put("throughput", rps);
                job.put("totalProcessed", processed);
                job.put("runningTasks", runningTasks);
                job.put("parallelism", parallelism);
                job.put("checkpointCount", checkpointCount);
                job.put("lastCheckpointTime", lastCheckpointTime);
                jobList.add(job);
            }
            stats.put("jobs", jobList);

        } catch (Exception e) {
            log.error("获取Flink作业统计信息失败：{}", e.getMessage(), e);
            stats.put("status", "ERROR");
            stats.put("recordsProcessed", 0L);
            stats.put("recordsPerSecond", 0.0);
            stats.put("jobs", new ArrayList<>());
            stats.put("error", e.getMessage());
        }
        return stats;
    }

    /**
     * 检查 Flink 是否可用（最近 2 分钟内有更新）。
     */
    public boolean isAvailable() {
        try {
            long now = System.currentTimeMillis();
            return readFlinkRedisMetrics(now).lastUpdateTime() > now - SUBTASK_METRIC_FRESHNESS_MS;
        } catch (Exception e) {
            log.warn("检查Flink可用性失败：{}", e.getMessage());
            return false;
        }
    }

    private FlinkRedisMetrics readFlinkRedisMetrics(long now) {
        try {
            return readFlinkRedisMetricsInternal(now);
        } catch (Exception exception) {
            log.warn("读取 Flink Redis 分桶指标失败，保留 REST 作业状态判断: {}", exception.getMessage());
            return new FlinkRedisMetrics(0L, 0.0d, 0L, 0);
        }
    }

    private FlinkRedisMetrics readFlinkRedisMetricsInternal(long now) {
        long processed = MonitoringUtils.toLong(
                redisTemplate.opsForValue().get(RedisKeys.FLINK_RECORDS_PROCESSED));
        Map<String, String> lastUpdates = RedisScanSupport.scanValues(
                redisTemplate,
                RedisKeys.FLINK_SUBTASK_MONITOR_PREFIX + "*:last_update",
                MAX_SCANNED_SUBTASKS);
        if (lastUpdates.isEmpty()) {
            return new FlinkRedisMetrics(processed, 0.0d, 0L, 0);
        }

        List<String> activeRpsKeys = new ArrayList<>();
        long latestUpdate = 0L;
        for (Map.Entry<String, String> entry : lastUpdates.entrySet()) {
            String value = entry.getValue();
            long lastUpdate = MonitoringUtils.toLong(value);
            if (lastUpdate <= 0L || lastUpdate > now + SUBTASK_METRIC_FRESHNESS_MS
                    || now - lastUpdate > SUBTASK_METRIC_FRESHNESS_MS) {
                continue;
            }
            latestUpdate = Math.max(latestUpdate, lastUpdate);
            String lastUpdateKey = entry.getKey();
            activeRpsKeys.add(lastUpdateKey.substring(0, lastUpdateKey.length() - "last_update".length())
                    + "records_per_second");
        }

        List<String> rpsValues = activeRpsKeys.isEmpty()
                ? List.of()
                : redisTemplate.opsForValue().multiGet(activeRpsKeys);
        double recordsPerSecond = rpsValues == null
                ? 0.0d
                : rpsValues.stream().mapToDouble(MonitoringUtils::toDouble).sum();
        return new FlinkRedisMetrics(processed, recordsPerSecond, latestUpdate, activeRpsKeys.size());
    }

    private record FlinkRedisMetrics(
            long recordsProcessed,
            double recordsPerSecond,
            long lastUpdateTime,
            int activeSubtasks) {
    }

    // ── Private helpers ──────────────────────────────────────────────

    private int fetchParallelism(String jobId) {
        try {
            String url = String.format(FLINK_JOB_CONFIG_URL_TEMPLATE, jobId);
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

    private Map<String, Object> fetchCheckpointStats(String jobId) {
        Map<String, Object> result = new HashMap<>();
        try {
            String url = String.format(FLINK_CHECKPOINT_URL_TEMPLATE, jobId);
            ResponseEntity<Map<String, Object>> response = getFlinkMap(url);
            Map<String, Object> body = response.getBody();
            if (!response.getStatusCode().is2xxSuccessful() || body == null) return result;
            Map<?, ?> counts = body.get("counts") instanceof Map<?, ?> map ? map : Map.of();
            long completed = MonitoringUtils.toLong(counts.get("completed"));
            result.put("checkpointCount", completed);

            long lastCkTime = 0L;
            Object latestObj = body.get("latest");
            if (latestObj instanceof Map<?, ?> latest) {
                Object completedObj = latest.get("completed");
                if (completedObj instanceof Map<?, ?> completedMap) {
                    lastCkTime = MonitoringUtils.toLong(completedMap.get("latest_ack_timestamp"));
                    if (lastCkTime <= 0) lastCkTime = MonitoringUtils.toLong(completedMap.get("ack_timestamp"));
                    if (lastCkTime <= 0) lastCkTime = MonitoringUtils.toLong(completedMap.get("timestamp"));
                }
            }
            result.put("lastCheckpointTime", lastCkTime);
        } catch (Exception ex) {
            log.warn("获取Flink checkpoint信息失败: {}", ex.getMessage());
        }
        return result;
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

    private boolean isActiveFlinkState(String state) {
        if (state == null || state.isBlank()) return false;
        return switch (state.toUpperCase()) {
            case "RUNNING", "RESTARTING", "CREATED", "INITIALIZING", "DEPLOYING",
                 "RECONCILING", "CANCELLING", "FAILING" -> true;
            default -> false;
        };
    }
}
