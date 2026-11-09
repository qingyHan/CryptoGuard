package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.dto.PageResult;
import com.crypto.api.dto.PaperTradingBarRequest;
import com.crypto.api.dto.PaperTradingRealtimeFeedRequest;
import com.crypto.api.dto.PaperTradingStartRequest;
import com.crypto.api.dto.Trade;
import com.crypto.api.service.PaperTradingService;
import com.crypto.api.service.support.PaperTradingAccountSummary;
import com.crypto.api.service.support.PaperTradingSnapshot;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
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

    /** 当前用户的账户（未删除），按更新时间倒序；size 1–100。 */
    @GetMapping("/accounts")
    public ApiResponse<PageResult<PaperTradingAccountSummary>> list(
            @RequestParam(defaultValue = "1") long current,
            @RequestParam(defaultValue = "20") long size) {
        return ApiResponse.success(paperTradingService.listAccounts(current, size));
    }

    /** 停止后账户只读：喂数返回 409，自动喂数不再选中它。 */
    @PostMapping("/accounts/{accountId}/stop")
    public ApiResponse<PaperTradingSnapshot> stop(@PathVariable String accountId) {
        return ApiResponse.success(paperTradingService.stop(accountId));
    }

    /** 软删除：之后对列表、详情、成交与喂数均不可见。 */
    @DeleteMapping("/accounts/{accountId}")
    public ApiResponse<Void> delete(@PathVariable String accountId) {
        paperTradingService.delete(accountId);
        return ApiResponse.success();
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
