package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.config.GlobalExceptionHandler;
import com.crypto.api.exception.ClickHouseQueryException;
import com.crypto.api.service.AnalysisService;
import com.crypto.common.utils.DateTimeUtil;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

class ArbitrageControllerTest {

    @Test
    void unavailableArbitrageSourceMustReturnFailureInsteadOfEmptySuccess() throws Exception {
        AnalysisService service = mock(AnalysisService.class);
        when(service.getArbitrageAlerts(null, null, null, 24, 1000))
                .thenThrow(new ClickHouseQueryException("queryArbitrageAlerts",
                        new DataAccessResourceFailureException("secret-database-details")));
        MockMvcBuilders.standaloneSetup(new ArbitrageController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build()
                .perform(get("/api/arbitrage/opportunities"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(503))
                .andExpect(jsonPath("$.message").value("数据服务暂不可用，请稍后重试"))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    void missingSpreadsRemainUnknownAndZeroParticipatesInAggregates() {
        AnalysisService service = mock(AnalysisService.class);
        ArbitrageController controller = new ArbitrageController(service);
        when(service.getArbitrageAlerts(null, null, null, 24, 1000)).thenReturn(List.of(
                Map.of("symbol", "BTC-USDT", "route", "A -> B", "spread_pct", 0.0d,
                        "detected_at", LocalDateTime.of(2026, 10, 3, 1, 0)),
                Map.of("symbol", "BTC-USDT", "route", "A -> B", "spread_pct", 2.0d,
                        "detected_at", LocalDateTime.of(2026, 10, 3, 2, 0)),
                Map.of("symbol", "ETH-USDT", "route", "C -> D", "spread_pct", Double.NaN),
                Map.of("symbol", "SOL-USDT", "route", "E -> F", "spread_pct", false)));
        Map<String, Object> data = controller.opportunities(null, null, null, 24, 120).getData();
        Map<?, ?> summary = (Map<?, ?>) data.get("summary");
        // 样本都来自独立作业（毛价差口径，FR-23）
        assertEquals(1.0d, summary.get("gross_avg_spread_pct"));
        assertEquals(2.0d, summary.get("gross_max_spread_pct"));
        assertNull(summary.get("net_avg_spread_pct"));
        List<?> routes = (List<?>) data.get("topRoutes");
        assertEquals(1.0d, ((Map<?, ?>) routes.getFirst()).get("gross_avg_spread_pct"));
        assertNull(((Map<?, ?>) routes.getLast()).get("gross_max_spread_pct"));
        List<?> symbols = (List<?>) data.get("topSymbols");
        assertNull(((Map<?, ?>) symbols.getLast()).get("gross_max_spread_pct"));

        when(service.getArbitrageAlerts(null, null, null, 24, 1000)).thenReturn(List.of());
        summary = (Map<?, ?>) controller.opportunities(null, null, null, 24, 120).getData().get("summary");
        assertNull(summary.get("gross_avg_spread_pct"));
        assertNull(summary.get("gross_max_spread_pct"));
        assertNull(summary.get("net_avg_spread_pct"));
        assertNull(summary.get("net_max_spread_pct"));
        assertEquals(0, summary.get("total_alerts"));
    }

    @Test
    void grossAndNetSpreadsAreAggregatedApart() {
        // FR-23：此前 avg/max 把独立作业的毛价差与主链的净价差放在一起平均
        AnalysisService service = mock(AnalysisService.class);
        ArbitrageController controller = new ArbitrageController(service);
        when(service.getArbitrageAlerts(null, null, null, 24, 1000)).thenReturn(List.of(
                Map.of("symbol", "BTC-USDT", "route", "A -> B", "spread_pct", 0.8d,
                        "detected_at", LocalDateTime.of(2026, 10, 3, 1, 0)),
                Map.of("symbol", "BTC-USDT", "route", "A -> B", "spread_pct", 0.4d,
                        "detected_at", LocalDateTime.of(2026, 10, 3, 2, 0))));
        when(service.getMainlineArbitrageAlerts(null, null, null, 24, 1000)).thenReturn(List.of(
                Map.of("symbol", "ETH-USDT", "route", "C -> D", "spread_pct", 0.1d,
                        "detected_at", LocalDateTime.of(2026, 10, 3, 5, 0))));

        Map<String, Object> data = controller.opportunities(null, null, null, 24, 120).getData();

        Map<?, ?> summary = (Map<?, ?>) data.get("summary");
        assertEquals(0.6d, (Double) summary.get("gross_avg_spread_pct"), 1e-9);
        assertEquals(0.8d, summary.get("gross_max_spread_pct"));
        assertEquals(0.1d, summary.get("net_avg_spread_pct"));
        assertEquals(0.1d, summary.get("net_max_spread_pct"));
        assertTrue(!summary.containsKey("avg_spread_pct") && !summary.containsKey("max_spread_pct"),
                "混合口径的字段不再返回");
        Map<?, ?> netRoute = ((List<?>) data.get("topRoutes")).stream().map(Map.class::cast)
                .filter(row -> "C -> D".equals(row.get("route"))).findFirst().orElseThrow();
        assertEquals(0.1d, netRoute.get("net_max_spread_pct"));
        assertNull(netRoute.get("gross_max_spread_pct"));
    }

    @Test
    void controllerShouldExposeOnlyUnversionedBasePath() {
        RequestMapping mapping = ArbitrageController.class.getAnnotation(RequestMapping.class);

        assertNotNull(mapping);
        assertTrue(Arrays.asList(mapping.value()).contains("/api/arbitrage"));
        // 版本号已彻底移除：控制器只应暴露无版本基路径，不得再有任何 /api/v2 别名
        assertEquals(1, mapping.value().length, "must not expose any versioned alias");
    }

    @Test
    void opportunitiesShouldExposeMergedSummaryLeadersAndItems() {
        AnalysisService analysisService = mock(AnalysisService.class);
        ArbitrageController controller = new ArbitrageController(analysisService);
        ReflectionTestUtils.setField(controller, "independentJobEnabled", true);
        ReflectionTestUtils.setField(controller, "mainlineAlertEnabled", true);
        ReflectionTestUtils.setField(controller, "mergeTimeToleranceSeconds", 60L);

        when(analysisService.getArbitrageAlerts("BTC-USDT", "OKX", 0.30d, 24, 1000)).thenReturn(List.of(
                Map.of(
                        "symbol", "BTC-USDT",
                        "route", "OKX -> Binance",
                        "low_exchange", "OKX",
                        "high_exchange", "Binance",
                        "spread_pct", 0.82d,
                        "detected_at", LocalDateTime.of(2026, 4, 20, 12, 0),
                        "source_type", "independent_job")));
        when(analysisService.getMainlineArbitrageAlerts("BTC-USDT", "OKX", 0.30d, 24, 1000)).thenReturn(List.of(
                Map.of(
                        "symbol", "BTC-USDT",
                        "route", "OKX -> Binance",
                        "low_exchange", "OKX",
                        "high_exchange", "Binance",
                        "spread_pct", 1.51d,
                        "detected_at", LocalDateTime.of(2026, 4, 20, 12, 0, 30),
                        "source_type", "mainline_alert")));

        ApiResponse<Map<String, Object>> response = controller.opportunities("BTC-USDT", "OKX", 0.30d, 24, 120);

        assertEquals(200, response.getCode());
        Map<String, Object> data = response.getData();
        assertNotNull(data);
        assertEquals("BTC-USDT", data.get("symbol"));
        assertEquals("OKX", data.get("exchange"));
        assertEquals(0.30d, (Double) data.get("minSpreadPct"));
        assertEquals(24, data.get("recentHours"));
        assertInstanceOf(Map.class, data.get("summary"));
        assertInstanceOf(List.class, data.get("topSymbols"));
        assertInstanceOf(List.class, data.get("topRoutes"));
        assertInstanceOf(Map.class, data.get("sourceBreakdown"));
        assertInstanceOf(List.class, data.get("items"));

        Map<?, ?> summary = (Map<?, ?>) data.get("summary");
        assertEquals(1, ((Number) summary.get("total_alerts")).intValue());
        assertEquals(1, ((Number) summary.get("unique_opportunity_count")).intValue());
        assertEquals(2, ((Number) summary.get("raw_event_count")).intValue());

        Map<?, ?> sourceBreakdown = (Map<?, ?>) data.get("sourceBreakdown");
        assertEquals(1, ((Number) sourceBreakdown.get("independentJobCount")).intValue());
        assertEquals(1, ((Number) sourceBreakdown.get("mainlineAlertCount")).intValue());
        assertEquals(1, ((Number) sourceBreakdown.get("uniqueOpportunityCount")).intValue());
        assertEquals(2, ((Number) sourceBreakdown.get("rawEventCount")).intValue());
        assertEquals(true, sourceBreakdown.get("independentJobEnabled"));
        assertEquals(true, sourceBreakdown.get("mainlineAlertEnabled"));

        List<?> items = (List<?>) data.get("items");
        Map<?, ?> merged = (Map<?, ?>) items.getFirst();
        assertEquals("merged", merged.get("source_type"));
        assertEquals("GROSS", merged.get("spread_basis"));
        assertEquals(0.82d, merged.get("spread_pct"), "不能用更大的净值覆盖毛值快照");
        assertInstanceOf(List.class, merged.get("sources"));
    }

    @Test
    void opportunitiesShouldNotMergeSameSourceEventsWithinTolerance() {
        AnalysisService analysisService = mock(AnalysisService.class);
        ArbitrageController controller = new ArbitrageController(analysisService);
        ReflectionTestUtils.setField(controller, "mergeTimeToleranceSeconds", 60L);

        when(analysisService.getArbitrageAlerts(null, null, null, 24, 1000)).thenReturn(List.of(
                Map.of(
                        "symbol", "ETH-USDT",
                        "route", "OKX -> Binance",
                        "low_exchange", "OKX",
                        "high_exchange", "Binance",
                        "spread_pct", 0.42d,
                        "detected_at", LocalDateTime.of(2026, 4, 20, 12, 0),
                        "source_type", "independent_job"),
                Map.of(
                        "symbol", "ETH-USDT",
                        "route", "OKX -> Binance",
                        "low_exchange", "OKX",
                        "high_exchange", "Binance",
                        "spread_pct", 0.46d,
                        "detected_at", LocalDateTime.of(2026, 4, 20, 12, 0, 30),
                        "source_type", "independent_job")));
        when(analysisService.getMainlineArbitrageAlerts(null, null, null, 24, 1000)).thenReturn(List.of());

        ApiResponse<Map<String, Object>> response = controller.opportunities(null, null, null, 24, 120);

        Map<String, Object> data = response.getData();
        assertNotNull(data);
        Map<?, ?> summary = (Map<?, ?>) data.get("summary");
        assertEquals(2, ((Number) summary.get("unique_opportunity_count")).intValue());
        assertEquals(2, ((Number) summary.get("raw_event_count")).intValue());
        List<?> items = (List<?>) data.get("items");
        assertEquals(2, items.size());
    }

    @Test
    void opportunitiesShouldKeepCrossSourceEventsOutsideMergeTolerance() {
        AnalysisService analysisService = mock(AnalysisService.class);
        ArbitrageController controller = new ArbitrageController(analysisService);
        ReflectionTestUtils.setField(controller, "mergeTimeToleranceSeconds", 60L);

        when(analysisService.getArbitrageAlerts(null, null, null, 24, 1000)).thenReturn(List.of(
                Map.of(
                        "symbol", "SOL-USDT",
                        "route", "Bybit -> OKX",
                        "low_exchange", "Bybit",
                        "high_exchange", "OKX",
                        "spread_pct", 0.38d,
                        "detected_at", LocalDateTime.of(2026, 4, 20, 12, 0),
                        "source_type", "independent_job")));
        when(analysisService.getMainlineArbitrageAlerts(null, null, null, 24, 1000)).thenReturn(List.of(
                Map.of(
                        "symbol", "SOL-USDT",
                        "route", "Bybit -> OKX",
                        "low_exchange", "Bybit",
                        "high_exchange", "OKX",
                        "spread_pct", 0.41d,
                        "detected_at", LocalDateTime.of(2026, 4, 20, 12, 1, 1),
                        "source_type", "mainline_alert")));

        ApiResponse<Map<String, Object>> response = controller.opportunities(null, null, null, 24, 120);

        Map<String, Object> data = response.getData();
        assertNotNull(data);
        Map<?, ?> summary = (Map<?, ?>) data.get("summary");
        assertEquals(2, ((Number) summary.get("unique_opportunity_count")).intValue());
        assertEquals(2, ((Number) summary.get("raw_event_count")).intValue());
    }

    @Test
    void opportunitiesShouldExposeEnablementIndependentlyFromRecentData() {
        AnalysisService analysisService = mock(AnalysisService.class);
        ArbitrageController controller = new ArbitrageController(analysisService);
        ReflectionTestUtils.setField(controller, "independentJobEnabled", true);
        ReflectionTestUtils.setField(controller, "mainlineAlertEnabled", false);
        when(analysisService.getArbitrageAlerts(null, null, null, 24, 1000)).thenReturn(List.of());
        when(analysisService.getMainlineArbitrageAlerts(null, null, null, 24, 1000)).thenReturn(List.of());

        ApiResponse<Map<String, Object>> response = controller.opportunities(null, null, null, 24, 120);

        assertEquals(200, response.getCode());
        Map<String, Object> data = response.getData();
        assertNotNull(data);
        Map<?, ?> sourceBreakdown = (Map<?, ?>) data.get("sourceBreakdown");
        assertEquals(true, sourceBreakdown.get("independentJobEnabled"));
        assertEquals(false, sourceBreakdown.get("mainlineAlertEnabled"));
        assertEquals(false, sourceBreakdown.get("independentJobHasRecentData"));
        assertEquals(false, sourceBreakdown.get("mainlineAlertHasRecentData"));
    }

    @Test
    void opportunitiesShouldUseUtcWindowForLast24hSummary() {
        AnalysisService analysisService = mock(AnalysisService.class);
        ArbitrageController controller = new ArbitrageController(analysisService);
        LocalDateTime within24h = DateTimeUtil.nowUtc().minusHours(23);
        LocalDateTime outside24h = DateTimeUtil.nowUtc().minusHours(25);

        when(analysisService.getArbitrageAlerts(null, null, null, 24, 1000)).thenReturn(List.of(
                Map.of(
                        "symbol", "BTC-USDT",
                        "route", "OKX -> Binance",
                        "low_exchange", "OKX",
                        "high_exchange", "Binance",
                        "spread_pct", 0.82d,
                        "detected_at", within24h,
                        "source_type", "independent_job"),
                Map.of(
                        "symbol", "ETH-USDT",
                        "route", "Bybit -> OKX",
                        "low_exchange", "Bybit",
                        "high_exchange", "OKX",
                        "spread_pct", 0.41d,
                        "detected_at", outside24h,
                        "source_type", "independent_job")));
        when(analysisService.getMainlineArbitrageAlerts(null, null, null, 24, 1000)).thenReturn(List.of());

        ApiResponse<Map<String, Object>> response = controller.opportunities(null, null, null, 24, 120);

        Map<String, Object> data = response.getData();
        assertNotNull(data);
        Map<?, ?> summary = (Map<?, ?>) data.get("summary");
        assertEquals(1L, summary.get("alerts_last_24h"));
        assertTrue(summary.get("latest_detected_at") instanceof LocalDateTime);
    }
}
