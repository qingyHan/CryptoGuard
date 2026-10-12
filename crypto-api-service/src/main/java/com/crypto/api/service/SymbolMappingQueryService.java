package com.crypto.api.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.crypto.api.dto.PageResult;
import com.crypto.api.dto.SymbolMappingView;
import com.crypto.api.entity.InstrumentDim;
import com.crypto.api.repository.InstrumentDimMapper;
import org.springframework.stereotype.Service;

import java.util.List;

/** 交易所符号映射的统一只读查询服务。 */
@Service
public class SymbolMappingQueryService {
    private static final long DEFAULT_PAGE = 1L;
    private static final long DEFAULT_SIZE = 100L;
    private static final long MAX_SIZE = 200L;

    private final InstrumentDimMapper instrumentDimMapper;

    public SymbolMappingQueryService(InstrumentDimMapper instrumentDimMapper) {
        this.instrumentDimMapper = instrumentDimMapper;
    }

    public PageResult<SymbolMappingView> listMappings(
            boolean enabledOnly,
            Long current,
            Long size) {
        long safeCurrent = current == null || current < 1 ? DEFAULT_PAGE : current;
        long safeSize = size == null ? DEFAULT_SIZE : Math.min(Math.max(size, 1L), MAX_SIZE);
        QueryWrapper<InstrumentDim> wrapper = orderedQuery(enabledOnly);
        Page<InstrumentDim> resultPage = instrumentDimMapper.selectPage(
                new Page<>(safeCurrent, safeSize), wrapper);
        List<SymbolMappingView> mappings = resultPage.getRecords().stream()
                .map(SymbolMappingView::from)
                .toList();
        return PageResult.of(safeCurrent, safeSize, resultPage.getTotal(), mappings);
    }

    public List<SymbolMappingView> listEnabledMappings() {
        return instrumentDimMapper.selectList(orderedQuery(true)).stream()
                .map(SymbolMappingView::from)
                .toList();
    }

    private static QueryWrapper<InstrumentDim> orderedQuery(boolean enabledOnly) {
        QueryWrapper<InstrumentDim> wrapper = new QueryWrapper<>();
        if (enabledOnly) {
            wrapper.eq("status", 1);
        }
        return wrapper.orderByAsc("std_symbol").orderByAsc("exchange");
    }
}
