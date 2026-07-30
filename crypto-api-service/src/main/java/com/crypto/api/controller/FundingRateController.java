package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.FundingRateHistoryResponse;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.service.FundingRateHistoryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 前端和人工分析使用的资金费率历史只读接口。 */
@RestController
@RequestMapping("/api/market/funding-rates")
public class FundingRateController {

    private final FundingRateHistoryService historyService;

    public FundingRateController(FundingRateHistoryService historyService) {
        this.historyService = historyService;
    }

    @GetMapping("/{symbol}")
    public ApiResponse<FundingRateHistoryResponse> history(
            @PathVariable String symbol,
            @RequestParam(defaultValue = "720") int hours,
            @RequestParam(defaultValue = "720") int limit) {
        try {
            return ApiResponse.success(historyService.history(symbol, hours, limit));
        } catch (IllegalArgumentException ex) {
            throw BusinessException.badRequest(ex.getMessage());
        }
    }
}
