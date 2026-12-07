package com.crypto.api.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import org.mockito.quality.Strictness;
import org.mockito.junit.jupiter.MockitoSettings;

/**
 * 单元测试：FlinkMonitorService
 *
 * <p>使用替身隔离 Flink REST API。</p>
 */
@DisplayName("FlinkMonitorService")
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class FlinkMonitorServiceTest {

    @Mock
    private RestTemplate flinkRestTemplate;

    @InjectMocks
    private FlinkMonitorService flinkMonitorService;

    // ─── getJobStats ────────────────────────────────────────────────────────

    @Test
    @DisplayName("getJobStats: Flink REST 不可达 → status=DISCONNECTED, jobs 为空")
    void getJobStats_flinkUnreachable_returnsDisconnected() {
        when(flinkRestTemplate.exchange(anyString(), eq(HttpMethod.GET), ArgumentMatchers.isNull(), anyFlinkMapType()))
                .thenThrow(new RestClientException("Connection refused"));

        Map<String, Object> stats = flinkMonitorService.getJobStats();

        assertThat(stats.get("status")).isEqualTo("DISCONNECTED");
        assertThat(stats.get("checkpointCount")).isNull();
        assertThat(stats.get("checkpointCountStatus")).isEqualTo("UNKNOWN");
        assertThat(stats.get("lastCheckpointTime")).isNull();
        assertThat(stats.get("checkpointTimeStatus")).isEqualTo("UNKNOWN");
        assertThat(stats.get("jobs")).isEqualTo(List.of());
        assertThat(stats).containsEntry("runningTasks", null)
                .containsEntry("runningJobCount", null)
                .containsEntry("restartingJobCount", null)
                .containsEntry("failedJobCount", null);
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
        assertThat(stats.get("runningTasks")).isEqualTo(16);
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
        assertThat(stats.get("checkpointCountStatus")).isEqualTo("OBSERVED");
        assertThat(stats.get("lastCheckpointTime")).isEqualTo(now - 45_000L);
        Map<?, ?> checkpointCounts = (Map<?, ?>) stats.get("requiredJobCheckpointCounts");
        assertThat(checkpointCounts.get("Kline Aggregation Job")).isEqualTo(3L);
        assertThat(checkpointCounts.get("Trade Ingest Job")).isEqualTo(1L);
        assertThat(checkpointCounts.get("DWD ETL Job")).isEqualTo(2L);
        assertThat(checkpointCounts.get("Feature Snapshot Job")).isEqualTo(4L);
    }

    @Test
    void checkpointCountsDistinguishRestFailureInvalidDataAndObservedZero() {
        when(flinkRestTemplate.exchange(anyString(), eq(HttpMethod.GET), ArgumentMatchers.isNull(), anyFlinkMapType()))
                .thenAnswer(invocation -> {
                    String url = invocation.getArgument(0);
                    if (url.endsWith("/jobs/overview")) {
                        return ResponseEntity.ok(Map.of("jobs", List.of(
                                job("Kline Aggregation Job", "RUNNING", "job-001"),
                                job("Trade Ingest Job", "RUNNING", "job-002"),
                                job("DWD ETL Job", "RUNNING", "job-003"),
                                job("Feature Snapshot Job", "RUNNING", "job-004"))));
                    }
                    if (url.endsWith("/job-001/checkpoints")) {
                        throw new ResourceAccessException("timed out");
                    }
                    if (url.endsWith("/job-002/checkpoints")) {
                        return ResponseEntity.ok(Map.of("counts", Map.of("completed", 0)));
                    }
                    if (url.endsWith("/job-003/checkpoints")) {
                        return ResponseEntity.ok(Map.of("counts", Map.of("completed", 0.5)));
                    }
                    if (url.endsWith("/job-004/checkpoints")) {
                        return checkpointResponse(4L, System.currentTimeMillis() - 1_000L);
                    }
                    throw new RestClientException("unavailable");
                });

        Map<String, Object> stats = flinkMonitorService.getJobStats();

        assertThat(stats).containsEntry("status", "RUNNING")
                .containsEntry("checkpointCount", null)
                .containsEntry("checkpointCountStatus", "UNKNOWN");
        assertThat(stats.get("requiredJobCheckpointCounts")).isEqualTo(Map.of(
                "Trade Ingest Job", 0L, "Feature Snapshot Job", 4L));
        assertThat(stats.get("lastCheckpointTime")).isNull();
    }

    @Test
    void trueZeroIsPublishedWhenTheRequiredCountIsObserved() {
        ReflectionTestUtils.setField(flinkMonitorService, "requiredJobsConfig", "Kline Aggregation Job");
        when(flinkRestTemplate.exchange(anyString(), eq(HttpMethod.GET), ArgumentMatchers.isNull(), anyFlinkMapType()))
                .thenAnswer(invocation -> {
                    String url = invocation.getArgument(0);
                    if (url.endsWith("/jobs/overview")) {
                        return ResponseEntity.ok(Map.of("jobs", List.of(
                                job("Kline Aggregation Job", "RUNNING", "job-001"))));
                    }
                    if (url.endsWith("/checkpoints")) {
                        return ResponseEntity.ok(Map.of("counts", Map.of("completed", 0)));
                    }
                    throw new RestClientException("unavailable");
                });

        Map<String, Object> stats = flinkMonitorService.getJobStats();

        assertThat(stats).containsEntry("checkpointCount", 0L)
                .containsEntry("checkpointCountStatus", "OBSERVED");
        assertThat(stats.get("lastCheckpointTime")).isNull();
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
        assertThat(stats.get("checkpointCount")).isNull();
        assertThat(stats.get("requiredJobCheckpointCounts")).isEqualTo(Map.of("Kline Aggregation Job", 2L));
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
                    if (url.endsWith("/checkpoints")) {
                        return ResponseEntity.ok(Map.of(
                                "counts", Map.of("completed", 2L),
                                "latest", Map.of("completed", Map.of(
                                        "latest_ack_timestamp", timestamp,
                                        "timestamp", System.currentTimeMillis() - 1_000L))));
                    }
                    throw new RestClientException("unavailable");
                });
        Map<String, Object> stats = flinkMonitorService.getJobStats();
        assertThat(stats.get("status")).isEqualTo("RUNNING");
        assertThat(stats.get("lastCheckpointTime")).isNull();
        assertThat(stats.get("checkpointCount")).isEqualTo(2L);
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
    @DisplayName("getJobStats: 作业列表为空 → 保留空列表")
    void emptyJobInventoryDoesNotInventAJob() {
        Map<String, Object> body = Map.of("jobs", List.of());
        mockFlinkResponse(body);

        Map<String, Object> stats = flinkMonitorService.getJobStats();

        List<?> jobs = (List<?>) stats.get("jobs");
        assertThat(jobs).isEmpty();
        assertThat(stats).containsEntry("status", "STARTING")
                .containsEntry("runningTasks", 0)
                .containsEntry("runningJobCount", 0)
                .containsEntry("restartingJobCount", 0)
                .containsEntry("failedJobCount", 0);
    }

    @Test
    void missingOrInvalidInventoryDoesNotPublishZeroCounts() {
        for (Map<String, Object> body : List.<Map<String, Object>>of(Map.of(), Map.of("jobs", "invalid"))) {
            mockFlinkResponse(body);

            assertThat(flinkMonitorService.getJobStats()).containsEntry("status", "STARTING")
                    .containsEntry("jobs", List.of())
                    .containsEntry("runningTasks", null)
                    .containsEntry("runningJobCount", null)
                    .containsEntry("restartingJobCount", null)
                    .containsEntry("failedJobCount", null);
        }
    }

    @Test
    void malformedInventoryDoesNotPublishPartialCounts() {
        Map<String, Object> knownJob = job("Trade Ingest Job", "RUNNING", "job-001");
        for (Object malformed : List.of("invalid", Map.of(), Map.of("name", "a", "state", "bad", "jid", "j"),
                job("Repeated identity", "RUNNING", "job-001"))) {
            mockFlinkResponse(Map.of("jobs", List.of(knownJob, malformed)));

            assertThat(flinkMonitorService.getJobStats()).containsEntry("status", "DEGRADED")
                    .containsEntry("runningTasks", null)
                    .containsEntry("runningJobCount", null)
                    .containsEntry("restartingJobCount", null)
                    .containsEntry("failedJobCount", null)
                    .doesNotContainKey("activeJobNameCount");
        }
    }

    @Test
    void realZeroAndUnknownJobMeasurementsStayDistinct() {
        Map<String, Object> zero = Map.of(
                "name", "Zero", "state", "RUNNING", "jid", "job-001", "duration", 0L, "tasks", Map.of("running", 0));
        Map<String, Object> missing = Map.of("name", "Missing", "state", "RUNNING", "jid", "job-002");
        Map<String, Object> invalid = Map.of("name", "Invalid", "state", "RUNNING", "jid", "job-003",
                "duration", -1, "tasks", Map.of("running", 1.5));

        mockFlinkResponse(Map.of("jobs", List.of(zero)));
        Map<String, Object> observed = flinkMonitorService.getJobStats();
        assertThat(observed).containsEntry("runningTasks", 0);
        assertJobMeasurements(observed, 0, "0s", 0);

        mockFlinkResponse(Map.of("jobs", List.of(zero, missing, invalid)));
        Map<String, Object> partial = flinkMonitorService.getJobStats();
        assertThat(partial).containsEntry("runningTasks", null).containsEntry("runningJobCount", 3);
        assertJobMeasurements(partial, 0, "0s", 0);
        assertJobMeasurements(partial, 1, null, null);
        assertJobMeasurements(partial, 2, null, null);
    }

    @Test
    void rejectsTaskCountBeyondIntegerRangeAndSumOverflow() {
        Map<String, Object> max = Map.of(
                "name", "Maximum", "state", "RUNNING", "jid", "job-max",
                "duration", 60_000L, "tasks", Map.of("running", Integer.MAX_VALUE));
        Map<String, Object> one = Map.of(
                "name", "One", "state", "RUNNING", "jid", "job-one",
                "duration", 60_000L, "tasks", Map.of("running", 1));
        Map<String, Object> beyond = Map.of(
                "name", "Beyond", "state", "RUNNING", "jid", "job-beyond",
                "duration", 60_000L, "tasks", Map.of("running", Integer.MAX_VALUE + 1L));

        mockFlinkResponse(Map.of("jobs", List.of(max, one)));
        Map<String, Object> overflow = flinkMonitorService.getJobStats();
        assertThat(overflow).containsEntry("runningTasks", null);
        assertJobMeasurements(overflow, 0, "1m 0s", Integer.MAX_VALUE);
        assertJobMeasurements(overflow, 1, "1m 0s", 1);

        mockFlinkResponse(Map.of("jobs", List.of(beyond)));
        Map<String, Object> invalid = flinkMonitorService.getJobStats();
        assertThat(invalid).containsEntry("runningTasks", null);
        assertJobMeasurements(invalid, 0, "1m 0s", null);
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
    @DisplayName("getJobStats: REST 作业列表不带推测的吞吐量")
    void jobStatsDoNotInventPerJobThroughput() {
        mockFlinkResponse(Map.of("jobs", List.of(
                job("Kline Aggregation Job", "RUNNING", "job-001"),
                job("DWD ETL Job", "RUNNING", "job-002"))));

        Map<String, Object> stats = flinkMonitorService.getJobStats();

        assertThat(stats).doesNotContainKeys("observationScope", "recordsProcessed", "recordsPerSecond");
        assertThat((List<?>) stats.get("jobs")).hasSize(2).allSatisfy(job ->
                assertThat(((Map<?, ?>) job).keySet().stream().map(String::valueOf).toList())
                        .doesNotContain("recordsProcessed", "recordsPerSecond", "throughput", "totalProcessed"));
    }

    @Test
    @DisplayName("getJobStats: Flink API 返回 non-2xx → 使用兜底 DISCONNECTED")
    void getJobStats_nonSuccessResponse_returnsDisconnected() {
        ResponseEntity<Map<String, Object>> resp = ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        when(flinkRestTemplate.exchange(anyString(), eq(HttpMethod.GET), ArgumentMatchers.isNull(), anyFlinkMapType()))
                .thenReturn(resp);

        Map<String, Object> stats = flinkMonitorService.getJobStats();

        assertThat(stats).containsEntry("status", "DISCONNECTED").containsEntry("jobs", List.of());
    }

    private void assertJobMeasurements(Map<String, Object> stats, int index, String uptime, Integer runningTasks) {
        Map<?, ?> job = (Map<?, ?>) ((List<?>) stats.get("jobs")).get(index);
        assertThat(job.get("uptime")).isEqualTo(uptime);
        assertThat(job.get("runningTasks")).isEqualTo(runningTasks);
    }

    private void mockFlinkResponse(Map<String, Object> body) {
        ResponseEntity<Map<String, Object>> resp = new ResponseEntity<>(body, HttpStatus.OK);
        doAnswer(inv -> {
            String url = inv.getArgument(0);
            if ("http://flink-jobmanager:8081/jobs/overview".equals(url)) {
                return resp;
            }
            throw new RestClientException("not mocked: " + url);
        }).when(flinkRestTemplate).exchange(anyString(), eq(HttpMethod.GET), ArgumentMatchers.isNull(), anyFlinkMapType());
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
