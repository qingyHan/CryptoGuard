package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.service.RuntimeLineageService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DataLineageControllerTest {

    @Test
    void nodesShouldBeServedFromRuntimeLineageService() {
        RuntimeLineageService runtimeLineageService = mock(RuntimeLineageService.class);
        RuntimeLineageService.RuntimeLineageGraph graph = new RuntimeLineageService.RuntimeLineageGraph(
                List.of(Map.of("name", "crypto-trades (raw)", "status", "RUNNING")),
                List.of(),
                Map.of("runningCount", 1L)
        );
        when(runtimeLineageService.describe()).thenReturn(graph);

        DataLineageController controller = new DataLineageController(runtimeLineageService);
        ApiResponse<List<Map<String, Object>>> response = controller.nodes();

        assertEquals(200, response.getCode());
        assertSame(graph.nodes(), response.getData());
    }

    @Test
    void summaryShouldBeServedFromRuntimeLineageService() {
        RuntimeLineageService runtimeLineageService = mock(RuntimeLineageService.class);
        RuntimeLineageService.RuntimeLineageGraph graph = new RuntimeLineageService.RuntimeLineageGraph(
                List.of(),
                List.of(),
                Map.of("riskCount", 2L)
        );
        when(runtimeLineageService.describe()).thenReturn(graph);

        DataLineageController controller = new DataLineageController(runtimeLineageService);
        ApiResponse<Map<String, Object>> response = controller.summary();

        assertEquals(200, response.getCode());
        assertSame(graph.summary(), response.getData());
    }
}
