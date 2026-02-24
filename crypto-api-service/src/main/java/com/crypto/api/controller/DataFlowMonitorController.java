package com.crypto.api.controller;

import com.crypto.api.repository.ClickHouseRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * 数据流监控控制器
 * <p>
 * 提供Kafka、Flink、ClickHouse、Redis等组件的实时监控数据，是系统运维监控的核心接口。
 * <p>
 * 主要功能：
 * <ul>
 * <li>Kafka监控：消息消费统计、消费延迟、吞吐量等</li>
 * <li>Flink监控：作业状态、任务数量、处理速度等</li>
 * <li>ClickHouse监控：写入统计、表大小、写入速度等</li>
 * <li>Redis监控：缓存命中率、内存使用、键数量等</li>
 * <li>数据流概览：整体系统健康状态</li>
 * <li>实时吞吐量：最近60秒的吞吐量数据</li>
 * </ul>
 * <p>
 * 数据来源：
 * <ul>
 * <li>Kafka/Flink/ClickHouse/Redis统计：从Redis缓存获取（由各组件定期更新）</li>
 * <li>Flink作业状态：直接从Flink JobManager REST API获取（实时状态）</li>
 * </ul>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@RestController
@RequestMapping("/api/monitor")
@CrossOrigin(origins = { "http://localhost:3000", "http://127.0.0.1:3000" })
public class DataFlowMonitorController {
    private static final long KAFKA_MESSAGE_STALE_THRESHOLD_MS = 30_000L;

    private final RedisTemplate<String, Object> redisTemplate;
    private final RestTemplate flinkRestTemplate;
    private final ClickHouseRepository clickHouseRepository;

    public DataFlowMonitorController(RedisTemplate<String, Object> redisTemplate,
            @org.springframework.beans.factory.annotation.Qualifier("flinkRestTemplate") RestTemplate flinkRestTemplate,
            ClickHouseRepository clickHouseRepository) {
        this.redisTemplate = redisTemplate;
        this.flinkRestTemplate = flinkRestTemplate;
        this.clickHouseRepository = clickHouseRepository;
    }

    /**
     * 获取Kafka消费统计
     * <p>
     * 获取Kafka消息消费的统计信息，包括消息接收数量、每秒消息数、消费延迟等。
     * <p>
     * 数据来源：从Redis缓存获取，由Kafka消费者定期更新。
     * <p>
     * 示例请求：{@code GET /api/monitor/kafka/stats}
     *
     * @return Kafka统计信息Map，包含消息接收数、每秒消息数、消费延迟、状态等
     */
    @GetMapping("/kafka/stats")
    public Map<String, Object> getKafkaStats() {
        Map<String, Object> stats = new HashMap<>();

        try {
            // 从Redis获取Kafka统计信息
            Object messagesReceived = redisTemplate.opsForValue().get("monitor:kafka:messages_received");
            Object messagesPerSecond = redisTemplate.opsForValue().get("monitor:kafka:messages_per_second");
            Object lastMessageTime = redisTemplate.opsForValue().get("monitor:kafka:last_message_time");
            Object consumerLag = redisTemplate.opsForValue().get("monitor:kafka:consumer_lag");

            // 转换数据类型（处理Redis返回的Object类型）
            long received = messagesReceived != null
                    ? (messagesReceived instanceof Number ? ((Number) messagesReceived).longValue()
                            : Long.parseLong(messagesReceived.toString()))
                    : 0L;
            double mps = messagesPerSecond != null
                    ? (messagesPerSecond instanceof Number ? ((Number) messagesPerSecond).doubleValue()
                            : Double.parseDouble(messagesPerSecond.toString()))
                    : 0.0;
            long lag = consumerLag != null
                    ? (consumerLag instanceof Number ? ((Number) consumerLag).longValue()
                            : Long.parseLong(consumerLag.toString()))
                    : 0L;
            long lastMessageTs = toLong(lastMessageTime);
            if (lastMessageTs <= 0L) {
                lastMessageTs = System.currentTimeMillis();
            }
            long lastMessageAgeMs = Math.max(0L, System.currentTimeMillis() - lastMessageTs);
            boolean stale = received > 0 && lastMessageAgeMs > KAFKA_MESSAGE_STALE_THRESHOLD_MS;

            stats.put("messagesReceived", received);
            stats.put("messagesPerSecond", mps);
            stats.put("lastMessageTime", lastMessageTs);
            stats.put("lastMessageAgeMs", lastMessageAgeMs);
            stats.put("consumerLag", lag);
            stats.put("lag", lag); // 别名
            if (received > 0) {
                stats.put("status", stale ? "DEGRADED" : "RUNNING");
                if (stale) {
                    stats.put("statusReason", "stale-no-new-messages");
                }
            } else {
                stats.put("status", "STARTING");
            }
            stats.put("topics", Arrays.asList("crypto-trades", "crypto-alerts"));

        } catch (Exception e) {
            log.error("获取Kafka统计信息失败：{}", e.getMessage(), e);
            stats.put("status", "ERROR");
            stats.put("messagesReceived", 0L);
            stats.put("messagesPerSecond", 0.0);
            stats.put("consumerLag", 0L);
            stats.put("error", e.getMessage());
        }

        return stats;
    }

    /**
     * 获取Flink作业统计 - 直接从Flink REST API获取真实状态
     * 
     * 本接口用于监控Flink流处理作业的运行状态，通过调用Flink JobManager的REST API
     * 获取实时的作业信息，而不是依赖可能过时的Redis缓存数据。
     * 
     * 获取的信息包括：
     * - 作业状态（RUNNING、FAILED、CANCELED等）
     * - 作业名称和运行时长
     * - 运行中的任务数量
     * - 并行度配置
     * 
     * 数据来源：
     * - Flink JobManager REST API：http://flink-jobmanager:8081/jobs/overview
     * - 如果无法连接Flink API，返回DISCONNECTED状态
     * 
     * 使用场景：
     * - 前端仪表盘显示Flink作业状态
     * - 系统监控和运维管理
     * - 故障排查和性能分析
     * 
     * @return Flink作业统计信息，包含状态、任务数、运行时长等
     */
    @GetMapping("/flink/jobs")
    @SuppressWarnings({ "unchecked", "rawtypes" })
    public Map<String, Object> getFlinkJobStats() {
        Map<String, Object> stats = new HashMap<>();

        try {
            // 使用注入的RestTemplate（避免每次创建新实例）
            String flinkUrl = "http://flink-jobmanager:8081/jobs/overview";

            String status = "STARTING";
            long processed = toLong(redisTemplate.opsForValue().get("monitor:flink:records_processed"));
            double rps = toDouble(redisTemplate.opsForValue().get("monitor:flink:records_per_second"));
            int runningTasks = 0;
            int parallelism = 0;
            long checkpointCount = 0L;
            long lastCheckpointTime = 0L;
            String jobName = "Kline Aggregation Job";
            long duration = 0L;
            String jobId = null;
            List<Map<String, Object>> jobList = new ArrayList<>();
            Map<String, Integer> activeJobNameCount = new HashMap<>();
            Set<String> requiredJobNames = Set.of(
                    "Kline Aggregation Job",
                    "Price Anomaly Detection Job",
                    "Volume Analysis Job");
            Set<String> runningRequiredJobs = new HashSet<>();
            int runningJobCount = 0;
            int restartingJobCount = 0;
            int failedJobCount = 0;

            try {
                ResponseEntity<Map> response = flinkRestTemplate.getForEntity(flinkUrl, Map.class);
                Map<String, Object> body = response.getBody();
                if (response.getStatusCode().is2xxSuccessful() && body != null) {
                    List<Map<String, Object>> jobs = (List<Map<String, Object>>) body.get("jobs");

                    if (jobs != null && !jobs.isEmpty()) {
                        Map<String, Object> targetJob = jobs.get(0); // 默认取第一个

                        for (Map<String, Object> job : jobs) {
                            String state = String.valueOf(job.getOrDefault("state", "UNKNOWN"));
                            String name = String.valueOf(job.getOrDefault("name", "Unknown Job"));
                            Object currentJobIdObj = job.get("jid") != null ? job.get("jid") : job.get("id");
                            String currentJobId = currentJobIdObj == null ? null : currentJobIdObj.toString();
                            long currentDuration = toLong(job.get("duration"));
                            int jobRunningTasks = 0;
                            Map<String, Object> tasks = (Map<String, Object>) job.get("tasks");
                            if (tasks != null) {
                                jobRunningTasks = ((Number) tasks.getOrDefault("running", 0)).intValue();
                            }
                            runningTasks += jobRunningTasks;

                            if (isRunningState(state)) {
                                runningJobCount++;
                                if (requiredJobNames.contains(name)) {
                                    runningRequiredJobs.add(name);
                                }
                            }
                            if ("RESTARTING".equalsIgnoreCase(state)) {
                                restartingJobCount++;
                            }
                            if ("FAILED".equalsIgnoreCase(state)) {
                                failedJobCount++;
                            }
                            if (isActiveFlinkState(state)) {
                                activeJobNameCount.merge(name, 1, Integer::sum);
                            }

                            Map<String, Object> item = new HashMap<>();
                            if (currentJobId != null && !currentJobId.isBlank()) {
                                item.put("jobId", currentJobId);
                            }
                            item.put("name", name);
                            item.put("status", state);
                            item.put("uptime", formatDuration(currentDuration));
                            item.put("runningTasks", jobRunningTasks);
                            item.put("recordsProcessed", processed);
                            item.put("recordsPerSecond", rps);
                            item.put("throughput", rps);
                            item.put("totalProcessed", processed);
                            jobList.add(item);

                            if (isRunningState(state)) {
                                targetJob = job;
                            }
                        }

                        String jobState = (String) targetJob.get("state");
                        jobId = (String) (targetJob.get("jid") != null ? targetJob.get("jid") : targetJob.get("id"));
                        jobName = (String) targetJob.getOrDefault("name", "Kline Aggregation Job");
                        duration = ((Number) targetJob.getOrDefault("duration", 0)).longValue();

                        boolean allRequiredRunning = runningRequiredJobs.containsAll(requiredJobNames);
                        boolean hasDuplicateActiveJobs = activeJobNameCount.values().stream().anyMatch(count -> count > 1);

                        // 同时满足“主作业全RUNNING + 无重复活跃作业 + 无重启”才算健康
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
                        stats.put("requiredJobs", requiredJobNames);
                        stats.put("runningRequiredJobs", runningRequiredJobs);
                        stats.put("hasDuplicateActiveJobs", hasDuplicateActiveJobs);
                        stats.put("activeJobNameCount", activeJobNameCount);
                    }
                }
            } catch (Exception flinkEx) {
                log.warn("无法连接Flink REST API: {}", flinkEx.getMessage());
                status = "DISCONNECTED";
            }

            if (jobId != null && !"DISCONNECTED".equals(status)) {
                parallelism = fetchFlinkParallelism(jobId);
                Map<String, Object> checkpointStats = fetchFlinkCheckpointStats(jobId);
                checkpointCount = toLong(checkpointStats.get("checkpointCount"));
                lastCheckpointTime = toLong(checkpointStats.get("lastCheckpointTime"));
            }
            if (parallelism <= 0) {
                parallelism = 4;
            }

            stats.put("recordsProcessed", processed);
            stats.put("recordsPerSecond", rps);
            stats.put("checkpointCount", checkpointCount);
            stats.put("lastCheckpointTime", lastCheckpointTime > 0 ? lastCheckpointTime : System.currentTimeMillis());
            stats.put("parallelism", parallelism);
            stats.put("status", status);
            stats.put("runningTasks", runningTasks);
            if (jobList.isEmpty()) {
                Map<String, Object> job = new HashMap<>();
                if (jobId != null) {
                    job.put("jobId", jobId);
                }
                job.put("name", jobName);
                job.put("status", status);
                job.put("uptime", formatDuration(duration));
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

    private boolean isRunningState(String state) {
        return "RUNNING".equalsIgnoreCase(state);
    }

    private boolean isActiveFlinkState(String state) {
        if (state == null || state.isBlank()) {
            return false;
        }
        return switch (state.toUpperCase()) {
            case "RUNNING", "RESTARTING", "CREATED", "INITIALIZING", "DEPLOYING", "RECONCILING", "CANCELLING",
                    "FAILING" -> true;
            default -> false;
        };
    }

    private String formatDuration(long millis) {
        if (millis <= 0)
            return "0s";
        long seconds = millis / 1000;
        long minutes = seconds / 60;
        long hours = minutes / 60;
        if (hours > 0) {
            return hours + "h " + (minutes % 60) + "m";
        } else if (minutes > 0) {
            return minutes + "m " + (seconds % 60) + "s";
        }
        return seconds + "s";
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    private int fetchFlinkParallelism(String jobId) {
        try {
            String url = "http://flink-jobmanager:8081/jobs/" + jobId + "/config";
            ResponseEntity<Map> response = flinkRestTemplate.getForEntity(url, Map.class);
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
                return 0;
            }
            Map<String, Object> body = response.getBody();
            Object direct = body.get("job-parallelism");
            if (direct instanceof Number number) {
                return number.intValue();
            }
            Object execConfigObj = body.get("execution-config");
            if (execConfigObj instanceof Map<?, ?> execConfig) {
                Object parallelismObj = execConfig.get("parallelism");
                if (parallelismObj instanceof Number number) {
                    return number.intValue();
                }
                try {
                    return Integer.parseInt(String.valueOf(parallelismObj));
                } catch (Exception ignore) {
                    return 0;
                }
            }
        } catch (Exception ex) {
            log.debug("获取Flink并行度失败: {}", ex.getMessage());
        }
        return 0;
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    private Map<String, Object> fetchFlinkCheckpointStats(String jobId) {
        Map<String, Object> result = new HashMap<>();
        try {
            String url = "http://flink-jobmanager:8081/jobs/" + jobId + "/checkpoints";
            ResponseEntity<Map> response = flinkRestTemplate.getForEntity(url, Map.class);
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
                return result;
            }
            Map<String, Object> body = response.getBody();
            Map<String, Object> counts = body.get("counts") instanceof Map
                    ? (Map<String, Object>) body.get("counts")
                    : new HashMap<>();
            long completed = toLong(counts.get("completed"));
            result.put("checkpointCount", completed);

            long lastCheckpointTime = 0L;
            Object latestObj = body.get("latest");
            if (latestObj instanceof Map<?, ?> latest) {
                Object completedObj = latest.get("completed");
                if (completedObj instanceof Map<?, ?> completedMap) {
                    lastCheckpointTime = toLong(completedMap.get("latest_ack_timestamp"));
                    if (lastCheckpointTime <= 0) {
                        lastCheckpointTime = toLong(completedMap.get("ack_timestamp"));
                    }
                    if (lastCheckpointTime <= 0) {
                        lastCheckpointTime = toLong(completedMap.get("timestamp"));
                    }
                }
            }
            result.put("lastCheckpointTime", lastCheckpointTime);
        } catch (Exception ex) {
            log.debug("获取Flink checkpoint信息失败: {}", ex.getMessage());
        }
        return result;
    }

    /**
     * 检查Flink是否可用
     * <p>
     * 通过检查Redis中Flink的最后更新时间来判断Flink是否正在运行。
     * <p>
     * 判断逻辑：如果最近2分钟内有更新，认为Flink正在运行。
     *
     * @return true表示Flink可用，false表示不可用
     */
    @SuppressWarnings("unused")
    private boolean checkFlinkAvailability() {
        try {
            // 检查最近是否有数据写入Redis
            Object lastUpdateTime = redisTemplate.opsForValue().get("monitor:flink:last_update");
            if (lastUpdateTime != null) {
                long lastUpdate = ((Number) lastUpdateTime).longValue();
                // 如果最近2分钟内有更新，认为Flink正在运行
                return (System.currentTimeMillis() - lastUpdate) < 120000;
            }
            return false;
        } catch (Exception e) {
            log.warn("检查Flink可用性失败：{}", e.getMessage());
            return false;
        }
    }

    /**
     * 获取ClickHouse写入统计
     * <p>
     * 获取ClickHouse数据库的写入统计信息，包括写入记录数、每秒写入数、表大小等。
     * <p>
     * 数据来源：从Redis缓存获取，由Flink作业定期更新。
     * <p>
     * 示例请求：{@code GET /api/monitor/clickhouse/stats}
     *
     * @return ClickHouse统计信息Map，包含写入记录数、写入速度、表大小、状态等
     */
    @GetMapping("/clickhouse/stats")
    public Map<String, Object> getClickHouseStats() {
        Map<String, Object> stats = new HashMap<>();

        try {
            // 从Redis获取ClickHouse统计
            Object recordsWritten = redisTemplate.opsForValue().get("monitor:clickhouse:records_written");
            Object writesPerSecond = redisTemplate.opsForValue().get("monitor:clickhouse:writes_per_second");
            Object lastWriteTime = redisTemplate.opsForValue().get("monitor:clickhouse:last_write_time");
            Object tableSize = redisTemplate.opsForValue().get("monitor:clickhouse:table_size");

            List<String> tables = Arrays.asList(
                    "trade_details",
                    "kline_data",
                    "ods_trade_raw",
                    "dwd_trade_norm",
                    "dws_fused_ticker_1s",
                    "dws_kline_1m",
                    "ads_feature_snapshot_1m",
                    "ads_model_signal_1m",
                    "ads_model_drift_1h",
                    "ads_dq_metrics_1m",
                    "ads_source_health_1m");

            long totalBytes = 0L;
            long totalRows = 0L;
            java.time.LocalDateTime lastWriteTs = null;
            List<Map<String, Object>> tableStats = clickHouseRepository.queryTableStorageStats(tables);
            for (Map<String, Object> row : tableStats) {
                totalBytes += toLong(row.get("bytes_on_disk"));
                totalRows += toLong(row.get("rows"));
                java.time.LocalDateTime rowTime = toLocalDateTime(row.get("last_write_time"));
                if (rowTime != null && (lastWriteTs == null || rowTime.isAfter(lastWriteTs))) {
                    lastWriteTs = rowTime;
                }
            }

            long recentKlines = clickHouseRepository.countRowsLastSeconds("kline_data", "insert_time", 60);
            long recentTrades = clickHouseRepository.countRowsLastSeconds("trade_details", "insert_time", 60);
            double wps = (recentKlines + recentTrades) / 60.0;

            java.time.LocalDateTime lastKline = clickHouseRepository.queryMaxTime("kline_data", "insert_time");
            java.time.LocalDateTime lastTrade = clickHouseRepository.queryMaxTime("trade_details", "insert_time");
            java.time.LocalDateTime lastWriteCandidate = maxDateTime(lastWriteTs, lastKline, lastTrade);

            long written = totalRows > 0 ? totalRows : toLong(recordsWritten);
            if (wps <= 0) {
                wps = toDouble(writesPerSecond);
            }

            long lastWrite = lastWriteCandidate != null ? toEpochMillis(lastWriteCandidate)
                    : (lastWriteTime != null ? toLong(lastWriteTime) : 0L);
            long now = System.currentTimeMillis();
            boolean healthy = lastWrite > 0 && (now - lastWrite) < 120000;

            stats.put("recordsWritten", written);
            stats.put("writesPerSecond", wps);
            stats.put("lastWriteTime", lastWrite > 0 ? lastWrite : now);
            stats.put("tableSize", totalBytes > 0 ? formatBytes(totalBytes) : (tableSize != null ? tableSize : "N/A"));
            stats.put("tableSizeBytes", totalBytes);
            stats.put("tableStats", tableStats);
            stats.put("status", healthy ? "RUNNING" : "STARTING");
            stats.put("tables", tables);

        } catch (Exception e) {
            log.error("获取ClickHouse统计信息失败：{}", e.getMessage(), e);
            stats.put("status", "ERROR");
            stats.put("error", e.getMessage());
        }

        return stats;
    }

    /**
     * 获取Redis缓存统计
     * <p>
     * 获取Redis缓存的统计信息，包括缓存命中率、内存使用、键数量等。
     * <p>
     * 数据来源：从Redis缓存获取，由系统定期更新。
     * <p>
     * 示例请求：{@code GET /api/monitor/redis/stats}
     *
     * @return Redis统计信息Map，包含缓存命中数、未命中数、键数量、内存使用、命中率等
     */
    @GetMapping("/redis/stats")
    public Map<String, Object> getRedisStats() {
        Map<String, Object> stats = new HashMap<>();

        try {
            // 从Redis获取缓存统计
            Object cacheHits = redisTemplate.opsForValue().get("monitor:redis:cache_hits");
            Object cacheMisses = redisTemplate.opsForValue().get("monitor:redis:cache_misses");
            Object keysCount = redisTemplate.opsForValue().get("monitor:redis:keys_count");
            Object memoryUsed = redisTemplate.opsForValue().get("monitor:redis:memory_used");
            Long dbSize = redisTemplate.execute((RedisCallback<Long>) connection -> connection.dbSize());

            long hits = toLong(cacheHits);
            long misses = toLong(cacheMisses);
            long count = keysCount != null ? toLong(keysCount) : (dbSize == null ? 0L : dbSize);

            stats.put("cacheHits", hits);
            stats.put("cacheMisses", misses);
            stats.put("keysCount", count);
            stats.put("memoryUsed", memoryUsed != null ? memoryUsed : "N/A");
            stats.put("status", "RUNNING");

            double hitRate = (hits + misses) > 0 ? (double) hits / (hits + misses) * 100 : 0.0;
            stats.put("hitRate", String.format("%.2f%%", hitRate));

        } catch (Exception e) {
            log.error("获取Redis统计信息失败：{}", e.getMessage(), e);
            stats.put("status", "ERROR");
            stats.put("error", e.getMessage());
        }

        return stats;
    }

    /**
     * 获取完整的数据流监控概览
     * <p>
     * 获取所有组件的监控数据，并判断整体系统健康状态。
     * <p>
     * 健康状态判断：
     * <ul>
     * <li>HEALTHY：所有组件状态为RUNNING</li>
     * <li>ERROR：任一组件状态为ERROR</li>
     * <li>STARTING：其他情况</li>
     * </ul>
     * <p>
     * 示例请求：{@code GET /api/monitor/overview}
     *
     * @return 数据流概览Map，包含Kafka、Flink、ClickHouse、Redis的统计信息和整体状态
     */
    @GetMapping("/overview")
    public Map<String, Object> getDataFlowOverview() {
        Map<String, Object> overview = new HashMap<>();

        try {
            Map<String, Object> kafkaStats = getKafkaStats();
            Map<String, Object> flinkStats = getFlinkJobStats();
            Map<String, Object> clickhouseStats = getClickHouseStats();
            Map<String, Object> redisStats = getRedisStats();

            overview.put("kafka", kafkaStats);
            overview.put("flink", flinkStats);
            overview.put("clickhouse", clickhouseStats);
            overview.put("redis", redisStats);
            overview.put("timestamp", System.currentTimeMillis());

            // 判断整体系统健康状态
            String kafkaStatus = (String) kafkaStats.getOrDefault("status", "STARTING");
            String flinkStatus = (String) flinkStats.getOrDefault("status", "STARTING");
            String clickhouseStatus = (String) clickhouseStats.getOrDefault("status", "STARTING");

            if ("ERROR".equals(kafkaStatus) || "ERROR".equals(flinkStatus) || "ERROR".equals(clickhouseStatus)
                    || "FAILED".equals(flinkStatus)) {
                overview.put("status", "ERROR");
            } else if ("RUNNING".equals(kafkaStatus)
                    && "RUNNING".equals(flinkStatus)
                    && "RUNNING".equals(clickhouseStatus)) {
                overview.put("status", "HEALTHY");
            } else if ("DEGRADED".equals(kafkaStatus)
                    || "DEGRADED".equals(flinkStatus)
                    || "DISCONNECTED".equals(flinkStatus)
                    || "STOPPED".equals(flinkStatus)) {
                overview.put("status", "DEGRADED");
            } else {
                overview.put("status", "STARTING");
            }

        } catch (Exception e) {
            log.error("获取数据流概览失败：{}", e.getMessage(), e);
            overview.put("status", "ERROR");
            overview.put("error", e.getMessage());

            // 即使出错也返回基本结构
            overview.put("kafka", new HashMap<>());
            overview.put("flink", new HashMap<>());
            overview.put("clickhouse", new HashMap<>());
            overview.put("redis", new HashMap<>());
        }

        return overview;
    }

    /**
     * 获取实时吞吐量数据
     * <p>
     * 获取最近60秒的吞吐量历史数据，用于前端绘制实时吞吐量图表。
     * <p>
     * 数据来源：从Redis缓存获取，键格式为monitor:throughput:{timestamp}。
     * <p>
     * 示例请求：{@code GET /api/monitor/throughput}
     *
     * @return 吞吐量数据Map，包含历史数据数组和当前值
     */
    @GetMapping("/throughput")
    public Map<String, Object> getThroughputData() {
        Map<String, Object> data = new HashMap<>();

        try {
            // 从Redis获取最近60秒的吞吐量数据（每秒一个数据点）
            List<Map<String, Object>> throughputHistory = new ArrayList<>();

            long now = System.currentTimeMillis();
            for (int i = 59; i >= 0; i--) {
                long timestamp = now - (i * 1000);
                String key = "monitor:throughput:" + (timestamp / 1000); // 使用秒级时间戳作为键

                Object value = redisTemplate.opsForValue().get(key);

                Map<String, Object> point = new HashMap<>();
                point.put("timestamp", timestamp);
                point.put("value", value != null ? toDouble(value) : 0.0);
                throughputHistory.add(point);
            }

            Object latest = redisTemplate.opsForValue().get("monitor:throughput:latest");
            data.put("history", throughputHistory);
            data.put("current", latest != null ? toDouble(latest)
                    : (throughputHistory.isEmpty() ? 0.0 : throughputHistory.get(throughputHistory.size() - 1).get("value")));

        } catch (Exception e) {
            log.error("获取吞吐量数据失败：{}", e.getMessage(), e);
            data.put("error", e.getMessage());
        }

        return data;
    }

    /**
     * 更新监控统计
     * <p>
     * 由Flink作业或其他组件调用，用于更新各组件的监控统计数据到Redis。
     * <p>
     * 请求体格式：
     * <pre>
     * {
     *   "component": "kafka|flink|clickhouse|redis",
     *   "metrics": {
     *     "key1": "value1",
     *     "key2": "value2"
     *   }
     * }
     * </pre>
     * <p>
     * 示例请求：{@code POST /api/monitor/update}
     *
     * @param stats 监控统计数据，包含组件名称和指标Map
     * @return 更新结果，包含是否成功和消息
     */
    @PostMapping("/update")
    @SuppressWarnings("unchecked")
    public Map<String, Object> updateMonitorStats(@RequestBody Map<String, Object> stats) {
        Map<String, Object> result = new HashMap<>();

        try {
            // 更新各组件统计数据到Redis（设置5分钟过期时间）
            String component = (String) stats.get("component");
            Map<String, Object> metrics = (Map<String, Object>) stats.get("metrics");

            if (component != null && metrics != null) {
                for (Map.Entry<String, Object> entry : metrics.entrySet()) {
                    String key = "monitor:" + component + ":" + entry.getKey();
                    redisTemplate.opsForValue().set(key, entry.getValue(), 5, TimeUnit.MINUTES);
                }

                result.put("success", true);
                result.put("message", "监控统计信息更新成功");
            } else {
                result.put("success", false);
                result.put("message", "统计信息格式无效");
            }

        } catch (Exception e) {
            log.error("更新监控统计信息失败：{}", e.getMessage(), e);
            result.put("success", false);
            result.put("error", e.getMessage());
        }

        return result;
    }

    /**
     * 获取系统运行时间
     * <p>
     * 计算系统从启动到现在的运行时间。
     * <p>
     * 数据来源：从Redis获取系统启动时间戳，与当前时间计算差值。
     *
     * @return 系统运行时间字符串，格式：Xh Ym（如：2h 30m）
     */
    @SuppressWarnings("unused")
    private String getUptime() {
        // 从Redis获取启动时间
        Object startTime = redisTemplate.opsForValue().get("monitor:system:start_time");
        if (startTime == null) {
            return "Unknown";
        }

        // 计算运行时间（当前时间 - 启动时间）
        long uptime = System.currentTimeMillis() - ((Number) startTime).longValue();
        long hours = TimeUnit.MILLISECONDS.toHours(uptime);
        long minutes = TimeUnit.MILLISECONDS.toMinutes(uptime) % 60;

        return String.format("%dh %dm", hours, minutes);
    }

    private long toLong(Object value) {
        if (value == null) {
            return 0L;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(value.toString());
        } catch (Exception e) {
            return 0L;
        }
    }

    private double toDouble(Object value) {
        if (value == null) {
            return 0.0;
        }
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        try {
            return Double.parseDouble(value.toString());
        } catch (Exception e) {
            return 0.0;
        }
    }

    private java.time.LocalDateTime toLocalDateTime(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof java.time.LocalDateTime time) {
            return time;
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toLocalDateTime();
        }
        if (value instanceof java.util.Date date) {
            return java.time.Instant.ofEpochMilli(date.getTime())
                    .atZone(java.time.ZoneId.systemDefault())
                    .toLocalDateTime();
        }
        try {
            return java.time.LocalDateTime.parse(value.toString());
        } catch (Exception ignore) {
            return null;
        }
    }

    private java.time.LocalDateTime maxDateTime(java.time.LocalDateTime... times) {
        java.time.LocalDateTime max = null;
        if (times == null) {
            return null;
        }
        for (java.time.LocalDateTime time : times) {
            if (time == null) {
                continue;
            }
            if (max == null || time.isAfter(max)) {
                max = time;
            }
        }
        return max;
    }

    private long toEpochMillis(java.time.LocalDateTime time) {
        if (time == null) {
            return 0L;
        }
        return time.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    private String formatBytes(long bytes) {
        if (bytes < 0) {
            return "N/A";
        }
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format("%.2f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024) {
            return String.format("%.2f MB", mb);
        }
        double gb = mb / 1024.0;
        return String.format("%.2f GB", gb);
    }
}
