package com.crypto.api.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.PageResult;
import com.crypto.api.dto.SymbolMappingView;
import com.crypto.api.entity.InstrumentDim;
import com.crypto.api.repository.InstrumentDimMapper;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 交易所符号映射接口。无版本路径是稳定入口，/api/v2 路径仅作兼容保留。
 */
@RestController
@RequestMapping({"/api/market", "/api/v2/market"})
public class SymbolMappingController {
    private static final long DEFAULT_PAGE = 1L;
    private static final long DEFAULT_SIZE = 100L;
    private static final long MAX_SIZE = 200L;

    private final InstrumentDimMapper instrumentDimMapper;

    public SymbolMappingController(InstrumentDimMapper instrumentDimMapper) {
        this.instrumentDimMapper = instrumentDimMapper;
    }

    @GetMapping("/mappings")
    public ApiResponse<PageResult<SymbolMappingView>> listMappings(
            @RequestParam(defaultValue = "true") boolean enabledOnly,
            @RequestParam(defaultValue = "1") Long current,
            @RequestParam(defaultValue = "100") Long size) {
        long safeCurrent = current == null || current < 1 ? DEFAULT_PAGE : current;
        long safeSize = size == null ? DEFAULT_SIZE : Math.min(Math.max(size, 1L), MAX_SIZE);
        QueryWrapper<InstrumentDim> wrapper = new QueryWrapper<>();
        if (enabledOnly) {
            wrapper.eq("status", 1);
        }
        wrapper.orderByAsc("std_symbol").orderByAsc("exchange");

        Page<InstrumentDim> page = new Page<>(safeCurrent, safeSize);
        Page<InstrumentDim> resultPage = instrumentDimMapper.selectPage(page, wrapper);
        List<SymbolMappingView> mappings = resultPage.getRecords().stream()
                .map(SymbolMappingView::from)
                .toList();
        return ApiResponse.success(PageResult.of(safeCurrent, safeSize, resultPage.getTotal(), mappings));
    }
}
