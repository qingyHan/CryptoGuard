package com.crypto.api.controller;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.crypto.api.dto.ApiResponse;
import com.crypto.api.entity.InstrumentDim;
import com.crypto.api.repository.InstrumentDimMapper;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 交易所符号映射接口（v2）
 */
@RestController
@RequestMapping("/api/v2/market")
public class SymbolMappingController {

    private final InstrumentDimMapper instrumentDimMapper;

    public SymbolMappingController(InstrumentDimMapper instrumentDimMapper) {
        this.instrumentDimMapper = instrumentDimMapper;
    }

    @GetMapping("/mappings")
    public ApiResponse<List<InstrumentDim>> listMappings(
            @RequestParam(defaultValue = "true") boolean enabledOnly) {
        QueryWrapper<InstrumentDim> wrapper = new QueryWrapper<>();
        if (enabledOnly) {
            wrapper.eq("status", 1);
        }
        List<InstrumentDim> mappings = instrumentDimMapper.selectList(wrapper);
        return ApiResponse.success(mappings);
    }
}
