package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.service.RuntimeLineageService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 数据血缘接口。
 *
 * <p>节点与边来自后端统一注册表，节点状态则由 Kafka / Flink / ClickHouse 运行态监控实时注入。
 * 当前还不是“自动采集所有 lineage 元数据”，但已经不再是完全静态的示意图。</p>
 */
@RestController
@RequiredArgsConstructor
@RequestMapping({"/api/lineage", "/api/v2/lineage"})
public class DataLineageController {

    private final RuntimeLineageService runtimeLineageService;

    @GetMapping("/nodes")
    public ApiResponse<List<Map<String, Object>>> nodes() {
        return ApiResponse.success(runtimeLineageService.describe().nodes());
    }

    @GetMapping("/links")
    public ApiResponse<List<Map<String, Object>>> links() {
        return ApiResponse.success(runtimeLineageService.describe().links());
    }

    @GetMapping("/summary")
    public ApiResponse<Map<String, Object>> summary() {
        return ApiResponse.success(runtimeLineageService.describe().summary());
    }
}
