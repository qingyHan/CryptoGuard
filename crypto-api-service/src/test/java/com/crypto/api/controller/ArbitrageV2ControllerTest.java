package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.service.AnalysisService;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ArbitrageV2ControllerTest {

    @Test
    void opportunitiesShouldExposeMergedSummaryLeadersAndItems() {
        AnalysisService analysisService = mock(AnalysisService.class);
        ArbitrageV2Controller controller = new ArbitrageV2Controller(analysisService);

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
                        "spread_pct", 0.51d,
                        "detected_at", LocalDateTime.of(2026, 4, 20, 11, 58),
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
        assertEquals(2, ((Number) summary.get("total_alerts")).intValue());

        Map<?, ?> sourceBreakdown = (Map<?, ?>) data.get("sourceBreakdown");
        assertEquals(1, ((Number) sourceBreakdown.get("independentJobCount")).intValue());
        assertEquals(1, ((Number) sourceBreakdown.get("mainlineAlertCount")).intValue());
    }
}
