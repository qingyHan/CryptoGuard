package com.crypto.api.controller;

import com.crypto.api.config.AuditLogPersistService;
import com.crypto.api.config.SecurityConfig;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.security.CustomUserDetailsService;
import com.crypto.api.security.JwtAuthenticationFilter;
import com.crypto.api.service.LatencyMonitorService;
import com.crypto.api.service.ReleaseGateService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = MonitorV2Controller.class)
@Import(SecurityConfig.class)
@SuppressWarnings("null")
class MonitorV2ControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private RedisTemplate<String, Object> redisTemplate;

    @MockitoBean
    private StringRedisTemplate stringRedisTemplate;

    @MockitoBean
    private DataFlowMonitorController dataFlowMonitorController;

    @MockitoBean
    private ClickHouseRepository clickHouseRepository;

    @MockitoBean
    private LatencyMonitorService latencyMonitorService;

    @MockitoBean
    private ReleaseGateService releaseGateService;

    @MockitoBean
    private JwtAuthenticationFilter jwtAuthenticationFilter;

    @MockitoBean
    private CustomUserDetailsService customUserDetailsService;

    @MockitoBean
    private AuditLogPersistService auditLogPersistService;

    @BeforeEach
    void passThroughJwtFilter() throws Exception {
        doAnswer(invocation -> {
            ServletRequest request = invocation.getArgument(0);
            ServletResponse response = invocation.getArgument(1);
            FilterChain chain = invocation.getArgument(2);
            chain.doFilter(request, response);
            return null;
        }).when(jwtAuthenticationFilter).doFilter(any(ServletRequest.class), any(ServletResponse.class), any(FilterChain.class));
    }

    @Test
    void releaseGateShouldReturnAggregatedReadinessPayload() throws Exception {
        Map<String, ReleaseGateService.SchemaTableCheck> schemaTables = new LinkedHashMap<>();
        schemaTables.put("ads_feature_snapshot_1m", new ReleaseGateService.SchemaTableCheck(
                true,
                List.of("std_symbol", "ts", "rsi", "macd", "vol", "trend"),
                List.of("std_symbol", "ts", "rsi", "macd", "vol", "trend"),
                List.of(),
                List.of()));

        when(releaseGateService.evaluate()).thenReturn(new ReleaseGateService.ReleaseGateSnapshot(
                "PASS",
                true,
                1_776_420_000_000L,
                true,
                schemaTables,
                new ReleaseGateService.BacktestPersistenceCheck(true, "PASS", "backtest_runs.result_json available"),
                new ReleaseGateService.FlinkCheckpointCheck(
                        true,
                        "PASS",
                        "RUNNING",
                        3L,
                        1_776_419_940_000L,
                        60_000L,
                        List.of("Kline Aggregation Job"),
                        List.of("Kline Aggregation Job"),
                        List.of(),
                        List.of()),
                new ReleaseGateService.WebSocketTransportCheck(
                        true,
                        "PASS",
                        200,
                        true,
                        List.of()),
                new ReleaseGateService.CollectorIngressCheck(
                        true,
                        "PASS",
                        true,
                        false,
                        false,
                        3,
                        0.18d,
                        0L,
                        0L,
                        0L,
                        List.of()),
                new ReleaseGateService.FreshnessCheck(
                        true,
                        "PASS",
                        Map.of(
                                "trade_details", new ReleaseGateService.FreshnessTableCheck(true, "HEALTHY", 0L),
                                "kline_data", new ReleaseGateService.FreshnessTableCheck(true, "HEALTHY", 0L),
                                "dws_kline_1m", new ReleaseGateService.FreshnessTableCheck(true, "HEALTHY", 0L),
                                "ads_feature_snapshot_1m", new ReleaseGateService.FreshnessTableCheck(true, "HEALTHY", 0L)
                        ),
                        List.of(),
                        List.of()),
                List.of()));

        mockMvc.perform(get("/api/v2/monitor/release-gate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("PASS"))
                .andExpect(jsonPath("$.data.ready").value(true))
                .andExpect(jsonPath("$.data.schemaReady").value(true))
                .andExpect(jsonPath("$.data.schemaTables.ads_feature_snapshot_1m.ready").value(true))
                .andExpect(jsonPath("$.data.backtestPersistence.status").value("PASS"))
                .andExpect(jsonPath("$.data.flinkCheckpoint.status").value("PASS"))
                .andExpect(jsonPath("$.data.websocketTransport.status").value("PASS"))
                .andExpect(jsonPath("$.data.collectorIngress.status").value("PASS"))
                .andExpect(jsonPath("$.data.freshness.status").value("PASS"));
    }
}
