package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.PageResult;
import com.crypto.api.dto.SymbolMappingView;
import com.crypto.api.service.SymbolMappingQueryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 交易所符号映射接口。统一使用无版本路径（接口已彻底移除 v1/v2 版本前缀）。
 */
@RestController
@RequestMapping("/api/market")
public class SymbolMappingController {
    private final SymbolMappingQueryService queryService;

    public SymbolMappingController(SymbolMappingQueryService queryService) {
        this.queryService = queryService;
    }

    @GetMapping("/mappings")
    public ApiResponse<PageResult<SymbolMappingView>> listMappings(
            @RequestParam(defaultValue = "true") boolean enabledOnly,
            @RequestParam(defaultValue = "1") Long current,
            @RequestParam(defaultValue = "100") Long size) {
        return ApiResponse.success(queryService.listMappings(enabledOnly, current, size));
    }
}
