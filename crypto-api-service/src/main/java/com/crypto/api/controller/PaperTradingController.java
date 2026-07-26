package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.dto.PaperTradingBarRequest;
import com.crypto.api.dto.PaperTradingRealtimeFeedRequest;
import com.crypto.api.dto.PaperTradingStartRequest;
import com.crypto.api.dto.Trade;
import com.crypto.api.service.PaperTradingService;
import com.crypto.api.service.support.PaperTradingSnapshot;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/paper-trading")
public class PaperTradingController {

    private final PaperTradingService paperTradingService;

    public PaperTradingController(PaperTradingService paperTradingService) {
        this.paperTradingService = paperTradingService;
    }

    @PostMapping("/accounts")
    public ApiResponse<PaperTradingSnapshot> start(@Valid @RequestBody PaperTradingStartRequest request) {
        return ApiResponse.success(paperTradingService.start(request));
    }

    @GetMapping("/accounts/{accountId}")
    public ApiResponse<PaperTradingSnapshot> get(@PathVariable String accountId) {
        return ApiResponse.success(paperTradingService.get(accountId));
    }

    @PostMapping("/accounts/{accountId}/bars")
    public ApiResponse<PaperTradingSnapshot> onBar(@PathVariable String accountId,
            @Valid @RequestBody PaperTradingBarRequest request) {
        return ApiResponse.success(paperTradingService.onBar(accountId, request));
    }

    @PostMapping("/accounts/{accountId}/feed/realtime")
    public ApiResponse<PaperTradingSnapshot> feedRealtime(@PathVariable String accountId,
            @RequestBody(required = false) PaperTradingRealtimeFeedRequest request) {
        return ApiResponse.success(paperTradingService.feedRealtime(accountId,
                request == null ? new PaperTradingRealtimeFeedRequest() : request));
    }

    @GetMapping("/accounts/{accountId}/performance")
    public ApiResponse<BacktestResult> performance(@PathVariable String accountId) {
        return ApiResponse.success(paperTradingService.performance(accountId));
    }

    @GetMapping("/accounts/{accountId}/trades")
    public ApiResponse<List<Trade>> trades(@PathVariable String accountId) {
        return ApiResponse.success(paperTradingService.trades(accountId));
    }
}
