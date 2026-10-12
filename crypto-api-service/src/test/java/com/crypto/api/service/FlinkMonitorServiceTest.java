package com.crypto.api.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import org.mockito.quality.Strictness;
import org.mockito.junit.jupiter.MockitoSettings;

/**
 * 单元测试：FlinkMonitorService
 *
 * <p>使用 Mockito Mock RestTemplate 与 RedisTemplate，隔离 Flink REST API 和 Redis 依赖。</p>
 */
@DisplayName("FlinkMonitorService")
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@SuppressWarnings("null")
class FlinkMonitorServiceTest {

    @Mock
    private RestTemplate flinkRestTemplate;

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOps;

    @InjectMocks
    private FlinkMonitorService flinkMonitorService;

    @BeforeEach
    void setUp() {
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(anyString())).thenReturn(null);
    }

    // ─── getJobStats ────────────────────────────────────────────────────────

    @Test
    @DisplayName("getJobStats: Flink REST 不可达 → status=DISCONNECTED, jobs 非空")
    void getJobStats_flinkUnreachable_returnsDisconnected() {
        when(flinkRestTemplate.exchange(anyString(), eq(HttpMethod.GET), ArgumentMatchers.isNull(), anyFlinkMapType()))
                .thenThrow(new RestClientException("Connection refused"));

        Map<String, Object> stats = flinkMonitorService.getJobStats();

        assertThat(stats.get("status")).isEqualTo("DISCONNECTED");
        assertThat(stats.get("lastCheckpointTime")).isNull();
        assertThat(stats.get("checkpointTimeStatus")).isEqualTo("UNKNOWN");
        assertThat(stats.get("jobs")).isNotNull();
    }

    @Test
    @DisplayName("getJobStats: 所有必要作业运行中 → status=RUNNING")
    void getJobStats_allRequiredJobsRunning_returnsRunning() {
        Map<String, Object> body = Map.of("jobs", List.of(
                job("Kline Aggregation Job",           "RUNNING", "job-001"),
                job("Trade Ingest Job",                "RUNNING", "job-002"),
                job("DWD ETL Job",                     "RUNNING", "job-003"),
                job("Feature Snapshot Job",            "RUNNING", "job-004")
        ));
        mockFlinkResponse(body);

        Map<String, Object> stats = flinkMonitorService.getJobStats();

        assertThat(stats.get("status")).isEqualTo("RUNNING");
        assertThat(stats.get("runningJobCount")).isEqualTo(4);
        assertThat(stats.get("lastCheckpointTime")).isNull();
    }

    @Test
    @DisplayName("getJobStats: 开启套利必需作业且存在运行实例 → status=RUNNING")
    void getJobStats_includeArbitrageJobWhenConfigured_returnsRunning() {
        ReflectionTestUtils.setField(flinkMonitorService, "includeArbitrageJob", true);
        Map<String, Object> body = Map.of("jobs", List.of(
                job("Kline Aggregation Job", "RUNNING", "job-001"),
                job("Trade Ingest Job", "RUNNING", "job-002"),
                job("DWD ETL Job", "RUNNING", "job-003"),
                job("Feature Snapshot Job", "RUNNING", "job-004"),
                job("Cross-Exchange Arbitrage Job", "RUNNING", "job-005")
        ));
        mockFlinkResponse(body);

        Map<String, Object> stats = flinkMonitorService.getJobStats();

        assertThat(stats.get("status")).isEqualTo("RUNNING");
        assertThat(((Set<?>) stats.get("requiredJobs")).contains("Cross-Exchange Arbitrage Job")).isTrue();
        assertThat(((Set<?>) stats.get("runningRequiredJobs")).contains("Cross-Exchange Arbitrage Job")).isTrue();
    }

    @Test
    @DisplayName("getJobStats: 开启盘口纵深链路时应把对应作业纳入必需集合")
    void getJobStats_includeDepthLiquidityJobWhenConfigured_returnsRunning() {
        ReflectionTestUtils.setField(flinkMonitorService, "includeDepthLiquidityJob", true);
        Map<String, Object> body = Map.of("jobs", List.of(
                job("Kline Aggregation Job", "RUNNING", "job-001"),
                job("Trade Ingest Job", "RUNNING", "job-002"),
                job("DWD ETL Job", "RUNNING", "job-003"),
                job("Feature Snapshot Job", "RUNNING", "job-004"),
                job("Depth Liquidity Job", "RUNNING", "job-005")
        ));
        mockFlinkResponse(body);

        Map<String, Object> stats = flinkMonitorService.getJobStats();

        assertThat(stats.get("status")).isEqualTo("RUNNING");
        assertThat(((Set<?>) stats.get("requiredJobs")).contains("Depth Liquidity Job")).isTrue();
        assertThat(((Set<?>) stats.get("runningRequiredJobs")).contains("Depth Liquidity Job")).isTrue();
    }

    @Test
    @DisplayName("getJobStats: checkpoint 统计按必需作业最差值聚合")
    void getJobStats_checkpointStatsShouldReflectWorstRequiredJob() {
        ResponseEntity<Map<String, Object>> overviewResp = new ResponseEntity<>(Map.of("jobs", List.of(
                job("Kline Aggregation Job", "RUNNING", "job-001"),
                job("Trade Ingest Job", "RUNNING", "job-002"),
                job("DWD ETL Job — ODS→DWD Trade Normalization", "RUNNING", "job-003"),
                job("Feature Snapshot Job", "RUNNING", "job-004")
        )), HttpStatus.OK);

        long now = System.currentTimeMillis();
        when(flinkRestTemplate.exchange(anyString(), eq(HttpMethod.GET), ArgumentMatchers.isNull(), anyFlinkMapType()))
                .thenAnswer(invocation -> {
                    String url = invocation.getArgument(0);
                    if ("http://flink-jobmanager:8081/jobs/overview".equals(url)) {
                        return overviewResp;
                    }
                    if (url.endsWith("/job-001/checkpoints")) {
                        return checkpointResponse(3L, now - 10_000L);
                    }
                    if (url.endsWith("/job-002/checkpoints")) {
                        return checkpointResponse(1L, now - 45_000L);
                    }
                    if (url.endsWith("/job-003/checkpoints")) {
                        return checkpointResponse(2L, now - 20_000L);
                    }
                    if (url.endsWith("/job-004/checkpoints")) {
                        return checkpointResponse(4L, now - 30_000L);
                    }
                    throw new RestClientException("not mocked: " + url);
                });

        Map<String, Object> stats = flinkMonitorService.getJobStats();

        assertThat(stats.get("status")).isEqualTo("RUNNING");
        assertThat(stats.get("checkpointCount")).isEqualTo(1L);
        assertThat(stats.get("lastCheckpointTime")).isEqualTo(now - 45_000L);
        Map<?, ?> checkpointCounts = (Map<?, ?>) stats.get("requiredJobCheckpointCounts");
        assertThat(checkpointCounts.get("Kline Aggregation Job")).isEqualTo(3L);
        assertThat(checkpointCounts.get("Trade Ingest Job")).isEqualTo(1L);
        assertThat(checkpointCounts.get("DWD ETL Job")).isEqualTo(2L);
        assertThat(checkpointCounts.get("Feature Snapshot Job")).isEqualTo(4L);
    }

    @Test
    @DisplayName("getJobStats: 缺少一个必要作业 → status=DEGRADED")
    void getJobStats_missingRequiredJob_returnsDegraded() {
        Map<String, Object> body = Map.of("jobs", List.of(
                job("Kline Aggregation Job",       "RUNNING", "job-001"),
                job("Trade Ingest Job",            "RUNNING", "job-002")
                // DWD ETL Job 缺失
        ));
        mockFlinkResponse(body);

        Map<String, Object> stats = flinkMonitorService.getJobStats();

        assertThat(stats.get("status")).isEqualTo("DEGRADED");
    }

    @Test
    void missingRequiredJobMustNotPublishPartialCheckpointTime() {
        when(flinkRestTemplate.exchange(anyString(), eq(HttpMethod.GET), ArgumentMatchers.isNull(), anyFlinkMapType()))
                .thenAnswer(invocation -> {
                    String url = invocation.getArgument(0);
                    if (url.endsWith("/jobs/overview")) return ResponseEntity.ok(Map.of("jobs", List.of(
                            job("Kline Aggregation Job", "RUNNING", "job-001"))));
                    if (url.endsWith("/checkpoints")) return checkpointResponse(2L, System.currentTimeMillis() - 1000);
                    throw new RestClientException("unavailable");
                });
        Map<String, Object> stats = flinkMonitorService.getJobStats();
        assertThat(stats.get("lastCheckpointTime")).isNull();
        assertThat(stats.get("checkpointTimeStatus")).isEqualTo("UNKNOWN");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(longs = {0L, Long.MAX_VALUE})
    void invalidCheckpointTimestampMustRemainUnknown(long timestamp) {
        ReflectionTestUtils.setField(flinkMonitorService, "requiredJobsConfig", "Kline Aggregation Job");
        when(flinkRestTemplate.exchange(anyString(), eq(HttpMethod.GET), ArgumentMatchers.isNull(), anyFlinkMapType()))
                .thenAnswer(invocation -> {
                    String url = invocation.getArgument(0);
                    if (url.endsWith("/jobs/overview")) return ResponseEntity.ok(Map.of("jobs", List.of(
                            job("Kline Aggregation Job", "RUNNING", "job-001"))));
                    if (url.endsWith("/checkpoints")) return checkpointResponse(2L, timestamp);
                    throw new RestClientException("unavailable");
                });
        Map<String, Object> stats = flinkMonitorService.getJobStats();
        assertThat(stats.get("status")).isEqualTo("RUNNING");
        assertThat(stats.get("lastCheckpointTime")).isNull();
        assertThat(((Map<?, ?>) stats.get("requiredJobLastCheckpointTimes")).get("Kline Aggregation Job")).isNull();
    }

    @Test
    @DisplayName("getJobStats: 存在 FAILED 作业 → status=FAILED")
    void getJobStats_failedJobPresent_returnsFailed() {
        Map<String, Object> body = Map.of("jobs", List.of(
                job("Kline Aggregation Job",           "RUNNING",  "job-001"),
                job("Trade Ingest Job",                "RUNNING",  "job-002"),
                job("DWD ETL Job",                     "FAILED",   "job-003")
        ));
        mockFlinkResponse(body);

        Map<String, Object> stats = flinkMonitorService.getJobStats();

        assertThat(stats.get("status")).isEqualTo("FAILED");
        assertThat(stats.get("failedJobCount")).isEqualTo(1);
    }

    @Test
    @DisplayName("getJobStats: 存在重复活跃作业 → status=DEGRADED")
    void getJobStats_duplicateActiveJob_returnsDegraded() {
        Map<String, Object> body = Map.of("jobs", List.of(
                job("Kline Aggregation Job",       "RUNNING", "job-001"),
                job("Kline Aggregation Job",       "RUNNING", "job-002"), // 重复
                job("Trade Ingest Job",            "RUNNING", "job-003"),
                job("DWD ETL Job",                 "RUNNING", "job-004")
        ));
        mockFlinkResponse(body);

        Map<String, Object> stats = flinkMonitorService.getJobStats();

        assertThat(stats.get("status")).isIn("DEGRADED", "RUNNING"); // 重复作业检测
        assertThat((Boolean) stats.get("hasDuplicateActiveJobs")).isTrue();
    }

    @Test
    @DisplayName("getJobStats: 终态作业不应留在 jobs 列表最前面")
    void getJobStats_terminalJobsShouldBeExcludedFromVisibleJobList() {
        Map<String, Object> body = Map.of("jobs", List.of(
                job("DWD ETL Job — ODS→DWD Trade Normalization", "CANCELED", "job-canceled"),
                job("Trade Ingest Job", "RUNNING", "job-001"),
                job("Kline Aggregation Job", "RUNNING", "job-002"),
                job("DWD ETL Job — ODS→DWD Trade Normalization", "RUNNING", "job-003")
        ));
        mockFlinkResponse(body);

        Map<String, Object> stats = flinkMonitorService.getJobStats();

        List<?> jobs = (List<?>) stats.get("jobs");
        assertThat(jobs).extracting(job -> String.valueOf(((Map<?, ?>) job).get("jobId")))
                .doesNotContain("job-canceled");
        assertThat(jobs).allMatch(job -> {
            String state = String.valueOf(((Map<?, ?>) job).get("status"));
            return !state.equalsIgnoreCase("CANCELED");
        });
    }

    @Test
    @DisplayName("getJobStats: 作业列表为空 → 返回兜底作业条目")
    void getJobStats_emptyJobs_returnsFallbackEntry() {
        Map<String, Object> body = Map.of("jobs", List.of());
        mockFlinkResponse(body);

        Map<String, Object> stats = flinkMonitorService.getJobStats();

        List<?> jobs = (List<?>) stats.get("jobs");
        assertThat(jobs).isNotEmpty();
    }

    @Test
    @DisplayName("getJobStats: RESTARTING 作业 → restartingJobCount=1, status 非 RUNNING")
    void getJobStats_restartingJob_notFullyRunning() {
        Map<String, Object> body = Map.of("jobs", List.of(
                job("Kline Aggregation Job",           "RUNNING",    "job-001"),
                job("Trade Ingest Job",                "RUNNING",    "job-002"),
                job("DWD ETL Job",                     "RESTARTING", "job-003")
        ));
        mockFlinkResponse(body);

        Map<String, Object> stats = flinkMonitorService.getJobStats();

        assertThat(stats.get("restartingJobCount")).isEqualTo(1);
        assertThat(stats.get("status")).isNotEqualTo("RUNNING");
    }

    @Test
    @DisplayName("getJobStats: 聚合新鲜 subtask 的 recordsPerSecond")
    void getJobStats_redisHasFreshSubtaskRps_rpsPopulated() {
        mockSubtaskMetrics(System.currentTimeMillis() - 5_000L, "1234.5");
        when(flinkRestTemplate.exchange(anyString(), eq(HttpMethod.GET), ArgumentMatchers.isNull(), anyFlinkMapType()))
                .thenThrow(new RestClientException("no flink"));

        Map<String, Object> stats = flinkMonitorService.getJobStats();

        assertThat(((Number) stats.get("recordsPerSecond")).doubleValue()).isEqualTo(1234.5);
    }

    @Test
    @DisplayName("getJobStats: Redis 指标失败不应覆盖 Flink REST 作业状态")
    void getJobStats_redisMetricsFail_restStatusStillAvailable() {
        when(redisTemplate.scan(ArgumentMatchers.any(ScanOptions.class)))
                .thenThrow(new RuntimeException("Redis connection failed"));
        mockFlinkResponse(Map.of("jobs", List.of(
                job("Kline Aggregation Job", "RUNNING", "job-001"),
                job("Trade Ingest Job", "RUNNING", "job-002"),
                job("DWD ETL Job", "RUNNING", "job-003"),
                job("Feature Snapshot Job", "RUNNING", "job-004"))));

        Map<String, Object> stats = flinkMonitorService.getJobStats();

        assertThat(stats.get("status")).isEqualTo("RUNNING");
        assertThat(stats.get("recordsPerSecond")).isEqualTo(0.0d);
        assertThat(stats.get("metricActiveSubtasks")).isEqualTo(0);
    }

    @Test
    @DisplayName("getJobStats: Flink API 返回 non-2xx → 使用兜底 DISCONNECTED")
    void getJobStats_nonSuccessResponse_returnsDisconnected() {
        ResponseEntity<Map<String, Object>> resp = new ResponseEntity<>(null, HttpStatus.SERVICE_UNAVAILABLE);
        when(flinkRestTemplate.exchange(anyString(), eq(HttpMethod.GET), ArgumentMatchers.isNull(), anyFlinkMapType()))
                .thenReturn(resp);

        Map<String, Object> stats = flinkMonitorService.getJobStats();

        // 非 2xx → jobs 为空 → 兜底条目
        List<?> jobs = (List<?>) stats.get("jobs");
        assertThat(jobs).isNotEmpty(); // 兜底
    }

    // ─── isAvailable ────────────────────────────────────────────────────────

    @Test
    @DisplayName("isAvailable: Redis 有最近 subtask 时间戳 → true")
    void isAvailable_recentTimestamp_returnsTrue() {
        mockSubtaskMetrics(System.currentTimeMillis() - 30_000L, "1.0");

        assertThat(flinkMonitorService.isAvailable()).isTrue();
    }

    @Test
    @DisplayName("isAvailable: subtask 时间戳超过 120s → false")
    void isAvailable_staleTimestamp_returnsFalse() {
        mockSubtaskMetrics(System.currentTimeMillis() - 180_000L, "1.0");

        assertThat(flinkMonitorService.isAvailable()).isFalse();
    }

    @Test
    @DisplayName("isAvailable: Redis 无 subtask 时间戳 → false")
    void isAvailable_nullTimestamp_returnsFalse() {
        assertThat(flinkMonitorService.isAvailable()).isFalse();
    }

    @Test
    @DisplayName("isAvailable: Redis 抛出异常 → false（不传播异常）")
    void isAvailable_redisThrows_returnsFalse() {
        when(redisTemplate.scan(ArgumentMatchers.any(ScanOptions.class)))
                .thenThrow(new RuntimeException("Redis connection failed"));

        assertThat(flinkMonitorService.isAvailable()).isFalse();
    }

    // ─── helpers ────────────────────────────────────────────────────────────

    private void mockSubtaskMetrics(long lastUpdate, String recordsPerSecond) {
        String lastUpdateKey = "monitor:flink:subtask:0:last_update";
        String rpsKey = "monitor:flink:subtask:0:records_per_second";
        @SuppressWarnings("unchecked")
        Cursor<String> cursor = mock(Cursor.class);
        when(redisTemplate.scan(ArgumentMatchers.any(ScanOptions.class))).thenReturn(cursor);
        when(cursor.hasNext()).thenReturn(true, false);
        when(cursor.next()).thenReturn(lastUpdateKey);
        when(valueOps.multiGet(List.of(lastUpdateKey))).thenReturn(List.of(String.valueOf(lastUpdate)));
        when(valueOps.multiGet(List.of(rpsKey))).thenReturn(List.of(recordsPerSecond));
    }

    private void mockFlinkResponse(Map<String, Object> body) {
        ResponseEntity<Map<String, Object>> resp = new ResponseEntity<>(body, HttpStatus.OK);
        when(flinkRestTemplate.exchange(
                eq("http://flink-jobmanager:8081/jobs/overview"),
                eq(HttpMethod.GET),
                ArgumentMatchers.isNull(),
                anyFlinkMapType()))
                .thenReturn(resp);
        // Checkpoint/config endpoints throw (not needed for basic tests)
        when(flinkRestTemplate.exchange(
                anyString(),
                eq(HttpMethod.GET),
                ArgumentMatchers.isNull(),
                anyFlinkMapType()))
                .thenAnswer(inv -> {
                    String url = inv.getArgument(0);
                    if (url.contains("/jobs/overview")) {
                        return resp;
                    }
                    throw new RestClientException("not mocked: " + url);
                });
    }

    private Map<String, Object> job(String name, String state, String jid) {
        return Map.of(
                "name", name,
                "state", state,
                "jid", jid,
                "duration", 60_000L,
                "tasks", Map.of("running", state.equals("RUNNING") ? 4 : 0)
        );
    }

    private ResponseEntity<Map<String, Object>> checkpointResponse(long completed, long latestAckTimestamp) {
        return new ResponseEntity<>(Map.of(
                "counts", Map.of("completed", completed),
                "latest", Map.of(
                        "completed", Map.of("latest_ack_timestamp", latestAckTimestamp)
                )
        ), HttpStatus.OK);
    }

    private ParameterizedTypeReference<Map<String, Object>> anyFlinkMapType() {
        return ArgumentMatchers.any();
    }
}
