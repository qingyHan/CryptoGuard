package com.crypto.api.service;

import com.crypto.api.repository.StorageStatsRepository;
import com.crypto.api.service.support.BacktestRunSchemaSupport;
import com.crypto.api.service.support.SchedulerCoordinatorMonitorService;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class ReleaseGateOptionalDataPipelinesContractTest {

    @Test
    void 默认关闭时不应让可选盘口链路阻断发布门禁() {
        ReleaseGateService service = service();

        Map<?, ?> schema = ReflectionTestUtils.invokeMethod(service, "requiredSchema");
        List<?> freshness = ReflectionTestUtils.invokeMethod(service, "requiredFreshnessTables");
        List<?> idempotence = ReflectionTestUtils.invokeMethod(service, "requiredIdempotentTables");

        assertThat(schema.containsKey("dws_depth_liquidity_1m")).isFalse();
        assertThat(freshness.contains("dws_depth_liquidity_1m")).isFalse();
        assertThat(idempotence.contains("dws_depth_liquidity_1m")).isFalse();
    }

    @Test
    void 开启时应同步校验表结构新鲜度和重放幂等性() {
        ReleaseGateService service = service();
        ReflectionTestUtils.setField(service, "depthLiquidityRequired", true);

        Map<?, ?> schema = ReflectionTestUtils.invokeMethod(service, "requiredSchema");
        List<?> freshness = ReflectionTestUtils.invokeMethod(service, "requiredFreshnessTables");
        List<?> idempotence = ReflectionTestUtils.invokeMethod(service, "requiredIdempotentTables");

        assertThat(schema.containsKey("dws_depth_liquidity_1m")).isTrue();
        List<?> columns = (List<?>) schema.get("dws_depth_liquidity_1m");
        assertThat(columns.containsAll(List.of(
                "window_start", "window_end", "depth_drop_ratio", "processed_at"))).isTrue();
        assertThat(freshness.contains("dws_depth_liquidity_1m")).isTrue();
        assertThat(idempotence.contains("dws_depth_liquidity_1m")).isTrue();
    }

    @Test
    void 资金费率链路应独立按开关进入三类门禁() {
        ReleaseGateService service = service();
        ReflectionTestUtils.setField(service, "fundingHistoryRequired", true);

        Map<?, ?> schema = ReflectionTestUtils.invokeMethod(service, "requiredSchema");
        List<?> freshness = ReflectionTestUtils.invokeMethod(service, "requiredFreshnessTables");
        List<?> idempotence = ReflectionTestUtils.invokeMethod(service, "requiredIdempotentTables");

        assertThat(schema.containsKey("dws_funding_rate_1h")).isTrue();
        assertThat(((List<?>) schema.get("dws_funding_rate_1h")).containsAll(List.of(
                "bucket_time", "funding_interval_hours", "funding_rate", "basis_rate", "processed_at"))).isTrue();
        assertThat(freshness.contains("dws_funding_rate_1h")).isTrue();
        assertThat(idempotence.contains("dws_funding_rate_1h")).isTrue();
        assertThat(schema.containsKey("dws_depth_liquidity_1m")).isFalse();
    }

    private static ReleaseGateService service() {
        return new ReleaseGateService(
                mock(StorageStatsRepository.class),
                mock(BacktestRunSchemaSupport.class),
                mock(FlinkMonitorService.class),
                mock(LatencyMonitorService.class),
                mock(KafkaTopicMonitorService.class),
                mock(SchedulerCoordinatorMonitorService.class),
                mock(ModelVersionRegistry.class),
                mock(DqIncidentMonitorService.class),
                mock(RestTemplate.class));
    }
}
