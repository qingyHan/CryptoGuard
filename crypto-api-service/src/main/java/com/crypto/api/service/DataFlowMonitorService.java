package com.crypto.api.service;

import com.crypto.api.repository.StorageStatsRepository;
import com.crypto.api.service.support.RedisScanSupport;
import com.crypto.api.service.support.SchedulerCoordinatorMonitorService;
import com.crypto.common.constants.RedisKeys;
import com.crypto.common.utils.MonitoringUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
 */
@Slf4j
@Service
public class DataFlowMonitorService {
    private static final long KAFKA_MESSAGE_STALE_THRESHOLD_MS = 30_000L;

    private final StringRedisTemplate redisTemplate;
    private final StorageStatsRepository storageStatsRepository;
    private final FlinkMonitorService flinkMonitorService;
    private final KafkaTopicMonitorService kafkaTopicMonitorService;
    private final SchedulerCoordinatorMonitorService schedulerCoordinatorMonitorService;

    public DataFlowMonitorService(StringRedisTemplate redisTemplate,
            StorageStatsRepository storageStatsRepository,
            FlinkMonitorService flinkMonitorService,
            KafkaTopicMonitorService kafkaTopicMonitorService,
            SchedulerCoordinatorMonitorService schedulerCoordinatorMonitorService) {
        this.redisTemplate = redisTemplate;
        this.storageStatsRepository = storageStatsRepository;
        this.flinkMonitorService = flinkMonitorService;
        this.kafkaTopicMonitorService = kafkaTopicMonitorService;
        this.schedulerCoordinatorMonitorService = schedulerCoordinatorMonitorService;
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
    public Map<String, Object> getKafkaStats() {
        Map<String, Object> stats = new HashMap<>();

        try {
            // 从Redis获取Kafka统计信息
            Object messagesReceived = redisTemplate.opsForValue().get(RedisKeys.KAFKA_MESSAGES_RECEIVED);
            Object messagesPerSecond = redisTemplate.opsForValue().get(RedisKeys.KAFKA_MESSAGES_PER_SECOND);
            Object lastMessageTime = redisTemplate.opsForValue().get(RedisKeys.KAFKA_LAST_MESSAGE_TIME);
            Object consumerLag = redisTemplate.opsForValue().get(RedisKeys.KAFKA_CONSUMER_LAG);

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
            long lastMessageTs = MonitoringUtils.toLong(lastMessageTime);
            long observedAt = System.currentTimeMillis();
            // 缺失或未来时间不能用读取时间代替，否则旧计数会被误判为新消息。
            boolean validMessageTime = received > 0 && lastMessageTs > 0L && lastMessageTs <= observedAt;
            Long lastMessageAgeMs = validMessageTime ? observedAt - lastMessageTs : null;
            boolean stale = received > 0 && validMessageTime
                    && lastMessageAgeMs > KAFKA_MESSAGE_STALE_THRESHOLD_MS;
            KafkaTopicMonitorService.TopicHealthSnapshot topicHealth = kafkaTopicMonitorService.evaluate();

            stats.put("messagesReceived", received);
            stats.put("messagesPerSecond", mps);
            stats.put("lastMessageTime", validMessageTime ? lastMessageTs : null);
            stats.put("lastMessageAgeMs", lastMessageAgeMs);
            stats.put("messageTimeStatus", validMessageTime ? "OBSERVED" : "UNKNOWN");
            stats.put("consumerLag", lag);
            stats.put("lag", lag); // 别名
            stats.put("topicStats", topicHealth.topics());
            stats.put("requiredTopics", topicHealth.requiredTopics());
            stats.put("currentTradeSourceTopic", topicHealth.currentTradeSourceTopic());
            stats.put("topicGateStatus", topicHealth.status());
            stats.put("topicGateReasons", topicHealth.reasons());
            if (received > 0) {
                stats.put("status", stale || !validMessageTime ? "DEGRADED" : "RUNNING");
                if (!validMessageTime) {
                    stats.put("statusReason", "message-time-unavailable");
                } else if (stale) {
                    stats.put("statusReason", "stale-no-new-messages");
                }
            } else {
                stats.put("status", "STARTING");
            }
            stats.put("topics", List.copyOf(topicHealth.topics().keySet()));
            if (!topicHealth.ready()) {
                stats.put("status", received > 0 ? "DEGRADED" : "STARTING");
                stats.put("statusReason", String.join(",", topicHealth.reasons()));
            }

        } catch (Exception e) {
            log.error("获取Kafka统计信息失败：{}", e.getMessage(), e);
            stats.put("status", "ERROR");
            stats.put("messagesReceived", 0L);
            stats.put("messagesPerSecond", 0.0);
            stats.put("consumerLag", 0L);
            stats.put("error", "Kafka 统计获取失败");
        }

        return stats;
    }

    /**
     * 获取Flink作业统计 — 委托给 {@link FlinkMonitorService}。
     *
     * @return Flink作业统计信息
     */
    public Map<String, Object> getFlinkJobStats() {
        return flinkMonitorService.getJobStats();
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
    public Map<String, Object> getClickHouseStats() {
        Map<String, Object> stats = new HashMap<>();

        try {
            // 从Redis获取ClickHouse统计
            Object recordsWritten = redisTemplate.opsForValue().get(RedisKeys.CLICKHOUSE_RECORDS_WRITTEN);
            Object writesPerSecond = redisTemplate.opsForValue().get("monitor:clickhouse:writes_per_second");
            Object lastWriteTime = redisTemplate.opsForValue().get("monitor:clickhouse:last_write_time");
            Object tableSize = redisTemplate.opsForValue().get("monitor:clickhouse:table_size");

            List<String> tables = StorageStatsRepository.monitoringTables();

            long totalBytes = 0L;
            long totalRows = 0L;
            java.time.LocalDateTime lastWriteTs = null;
            List<Map<String, Object>> tableStats = storageStatsRepository.queryTableStorageStats(tables);
            for (Map<String, Object> row : tableStats) {
                totalBytes += MonitoringUtils.toLong(row.get("bytes_on_disk"));
                totalRows += MonitoringUtils.toLong(row.get("rows"));
                java.time.LocalDateTime rowTime = MonitoringUtils.toLocalDateTime(row.get("last_write_time"));
                if (rowTime != null && (lastWriteTs == null || rowTime.isAfter(lastWriteTs))) {
                    lastWriteTs = rowTime;
                }
            }

            long recentKlines = storageStatsRepository.countRowsLastSeconds("kline_data", "insert_time", 60);
            long recentTrades = storageStatsRepository.countRowsLastSeconds("trade_details", "insert_time", 60);
            long recentQuarantine = storageStatsRepository.countRowsLastSeconds("ads_dq_event_quarantine", "quarantined_at", 60);
            double wps = (recentKlines + recentTrades + recentQuarantine) / 60.0;

            java.time.LocalDateTime lastKline = storageStatsRepository.queryMaxTime("kline_data", "insert_time");
            java.time.LocalDateTime lastTrade = storageStatsRepository.queryMaxTime("trade_details", "insert_time");
            java.time.LocalDateTime lastQuarantine = storageStatsRepository.queryMaxTime("ads_dq_event_quarantine", "quarantined_at");
            java.time.LocalDateTime lastWriteCandidate = MonitoringUtils.maxDateTime(lastWriteTs, lastKline, lastTrade, lastQuarantine);

            long written = totalRows > 0 ? totalRows : MonitoringUtils.toLong(recordsWritten);
            if (wps <= 0) {
                wps = MonitoringUtils.toDouble(writesPerSecond);
            }

            long lastWrite = lastWriteCandidate != null ? MonitoringUtils.toEpochMillis(lastWriteCandidate)
                    : (lastWriteTime != null ? MonitoringUtils.toLong(lastWriteTime) : 0L);
            long now = System.currentTimeMillis();
            boolean healthy = lastWrite > 0 && (now - lastWrite) < 120000;

            stats.put("recordsWritten", written);
            stats.put("writesPerSecond", wps);
            stats.put("lastWriteTime", lastWrite > 0 ? lastWrite : now);
            stats.put("tableSize", totalBytes > 0 ? MonitoringUtils.formatBytes(totalBytes) : (tableSize != null ? tableSize : "N/A"));
            stats.put("tableSizeBytes", totalBytes);
            stats.put("tableStats", tableStats);
            stats.put("status", healthy ? "RUNNING" : "STARTING");
            stats.put("tables", tables);

        } catch (Exception e) {
            log.error("获取ClickHouse统计信息失败：{}", e.getMessage(), e);
            stats.put("status", "ERROR");
            stats.put("error", "ClickHouse 统计获取失败");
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
    public Map<String, Object> getRedisStats() {
        Map<String, Object> stats = new HashMap<>();

        try {
            // 从Redis获取缓存统计
            Object cacheHits = redisTemplate.opsForValue().get("monitor:redis:cache_hits");
            Object cacheMisses = redisTemplate.opsForValue().get("monitor:redis:cache_misses");
            Object keysCount = redisTemplate.opsForValue().get("monitor:redis:keys_count");
            Object memoryUsed = redisTemplate.opsForValue().get("monitor:redis:memory_used");
            Long dbSize = redisTemplate.execute((RedisCallback<Long>) connection -> connection.serverCommands().dbSize());

            long hits = MonitoringUtils.toLong(cacheHits);
            long misses = MonitoringUtils.toLong(cacheMisses);
            long count = keysCount != null ? MonitoringUtils.toLong(keysCount) : (dbSize == null ? 0L : dbSize);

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
            stats.put("error", "Redis 统计获取失败");
        }

        return stats;
    }

    public SchedulerCoordinatorMonitorService.CoordinatorHealthSnapshot getSchedulerStats() {
        return schedulerCoordinatorMonitorService.evaluate();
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
    public Map<String, Object> getDataFlowOverview() {
        Map<String, Object> overview = new HashMap<>();

        try {
            Map<String, Object> kafkaStats = getKafkaStats();
            Map<String, Object> flinkStats = getFlinkJobStats();
            Map<String, Object> clickhouseStats = getClickHouseStats();
            Map<String, Object> redisStats = getRedisStats();
            SchedulerCoordinatorMonitorService.CoordinatorHealthSnapshot schedulerStats = getSchedulerStats();

            overview.put("kafka", kafkaStats);
            overview.put("flink", flinkStats);
            overview.put("clickhouse", clickhouseStats);
            overview.put("redis", redisStats);
            overview.put("scheduler", schedulerStats);
            overview.put("timestamp", System.currentTimeMillis());

            // 判断整体系统健康状态
            String kafkaStatus = (String) kafkaStats.getOrDefault("status", "STARTING");
            String flinkStatus = (String) flinkStats.getOrDefault("status", "STARTING");
            String clickhouseStatus = (String) clickhouseStats.getOrDefault("status", "STARTING");
            String schedulerStatus = schedulerStats.status();

            if ("ERROR".equals(kafkaStatus) || "ERROR".equals(flinkStatus) || "ERROR".equals(clickhouseStatus)
                    || "FAILED".equals(flinkStatus)
                    || "ERROR".equals(schedulerStatus)) {
                overview.put("status", "ERROR");
            } else if ("RUNNING".equals(kafkaStatus)
                    && "RUNNING".equals(flinkStatus)
                    && "RUNNING".equals(clickhouseStatus)
                    && ("RUNNING".equals(schedulerStatus) || "LOCAL".equals(schedulerStatus))) {
                overview.put("status", "HEALTHY");
            } else if ("DEGRADED".equals(kafkaStatus)
                    || "DEGRADED".equals(flinkStatus)
                    || "DISCONNECTED".equals(flinkStatus)
                    || "STOPPED".equals(flinkStatus)
                    || "DEGRADED".equals(schedulerStatus)) {
                overview.put("status", "DEGRADED");
            } else {
                overview.put("status", "STARTING");
            }

        } catch (Exception e) {
            log.error("获取数据流概览失败：{}", e.getMessage(), e);
            overview.put("status", "ERROR");
            overview.put("error", "数据流概览获取失败");

            // 即使出错也返回基本结构
            overview.put("kafka", new HashMap<>());
            overview.put("flink", new HashMap<>());
            overview.put("clickhouse", new HashMap<>());
            overview.put("redis", new HashMap<>());
            overview.put("scheduler", new HashMap<>());
        }

        return overview;
    }

    /**
     * 获取实时吞吐量数据
     * <p>
     * 获取最近60秒的吞吐量历史数据，用于前端绘制实时吞吐量图表。
     * <p>
     * 数据来源：聚合 Redis 中每个 Flink subtask 的秒级分桶，避免多并行实例互相覆盖。
     * <p>
     * 示例请求：{@code GET /api/monitor/throughput}
     *
     * @return 吞吐量数据Map，包含历史数据数组和当前值
     */
    public Map<String, Object> getThroughputData() {
        Map<String, Object> data = new HashMap<>();

        try {
            long now = System.currentTimeMillis();
            long nowSecond = now / 1000L;
            long firstSecond = nowSecond - 59L;
            Map<Long, Double> totalsBySecond = new HashMap<>();
            Map<String, String> buckets = RedisScanSupport.scanValues(
                    redisTemplate,
                    RedisKeys.THROUGHPUT_SUBTASK_PREFIX + "*:*",
                    10_000);
            for (Map.Entry<String, String> entry : buckets.entrySet()) {
                String key = entry.getKey();
                int separator = key.lastIndexOf(':');
                if (separator < 0 || separator == key.length() - 1) {
                    continue;
                }
                try {
                    long epochSecond = Long.parseLong(key.substring(separator + 1));
                    if (epochSecond >= firstSecond && epochSecond <= nowSecond) {
                        totalsBySecond.merge(
                                epochSecond,
                                MonitoringUtils.toDouble(entry.getValue()),
                                Double::sum);
                    }
                } catch (NumberFormatException ignored) {
                    // latest、last_update 等非历史分桶不参与秒级聚合。
                }
            }

            for (int i = 59; i >= 0; i--) {
                totalsBySecond.putIfAbsent(nowSecond - i, 0.0d);
            }

            List<Map<String, Object>> throughputHistory = new ArrayList<>(60);
            for (long second = firstSecond; second <= nowSecond; second++) {
                Map<String, Object> point = new HashMap<>();
                point.put("timestamp", second * 1000L);
                point.put("value", totalsBySecond.getOrDefault(second, 0.0d));
                throughputHistory.add(point);
            }

            data.put("history", throughputHistory);
            data.put("current", totalsBySecond.getOrDefault(nowSecond, 0.0d));
            data.put("metricBucketCount", buckets.size());

        } catch (Exception e) {
            log.error("获取吞吐量数据失败：{}", e.getMessage(), e);
            data.put("error", "吞吐量数据获取失败");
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
    public Map<String, Object> updateMonitorStats(Map<String, Object> stats) {
        Map<String, Object> result = new HashMap<>();

        try {
            // 更新各组件统计数据到Redis（设置5分钟过期时间）
            String component = (String) stats.get("component");
            Object rawMetrics = stats.get("metrics");

            if (component != null && rawMetrics instanceof Map<?, ?> metrics) {
                for (Map.Entry<?, ?> entry : metrics.entrySet()) {
                    if (entry.getKey() == null) {
                        continue;
                    }
                    String key = "monitor:" + component + ":" + entry.getKey();
                    Object val = entry.getValue();
                    if (val != null) {
                        redisTemplate.opsForValue().set(key, String.valueOf(val), 5, TimeUnit.MINUTES);
                    }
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
            result.put("error", "监控统计信息更新失败");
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
        long uptime = System.currentTimeMillis() - MonitoringUtils.toLong(startTime);
        long hours = TimeUnit.MILLISECONDS.toHours(uptime);
        long minutes = TimeUnit.MILLISECONDS.toMinutes(uptime) % 60;

        return String.format("%dh %dm", hours, minutes);
    }

}
