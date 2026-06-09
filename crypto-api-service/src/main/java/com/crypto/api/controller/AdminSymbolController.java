package com.crypto.api.controller;

import com.crypto.api.dto.AdminSymbolSyncRequest;
import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.SymbolValidationRequest;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.service.ExchangeSymbolSyncService;
import com.crypto.api.service.SymbolConfigService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 管理端交易对目录接口
 */
@RestController
@RequestMapping({"/api/admin/symbols", "/api/v2/admin/symbols"})
public class AdminSymbolController {

    private final SymbolConfigService symbolConfigService;
    private final ExchangeSymbolSyncService exchangeSymbolSyncService;

    public AdminSymbolController(SymbolConfigService symbolConfigService,
            ExchangeSymbolSyncService exchangeSymbolSyncService) {
        this.symbolConfigService = symbolConfigService;
        this.exchangeSymbolSyncService = exchangeSymbolSyncService;
    }

    @GetMapping("/catalog")
    public ApiResponse<List<Map<String, Object>>> catalog(
            @RequestParam(defaultValue = "false") boolean onlyMissing,
            @RequestParam(required = false) String quoteCurrency,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") Integer minExchangeCount,
            @RequestParam(defaultValue = "false") Boolean enabledOnly) {
        return ApiResponse.success(symbolConfigService.getCandidateSymbols(
                onlyMissing,
                quoteCurrency,
                keyword,
                minExchangeCount,
                enabledOnly));
    }

    @PostMapping("/validate")
    public ApiResponse<SymbolConfigService.SymbolValidationResult> validate(@Valid @RequestBody SymbolValidationRequest request) {
        if (request == null || request.getSymbol() == null || request.getSymbol().isBlank()) {
            throw BusinessException.badRequest("symbol 不能为空");
        }
        SymbolConfigService.SymbolValidationResult result = symbolConfigService.validateCandidateSymbol(
                request.getSymbol(),
                request.getQuoteCurrency());
        if (!result.valid()) {
            throw BusinessException.badRequest(result.message());
        }
        return ApiResponse.success(result);
    }

    @PostMapping("/sync")
    public ApiResponse<Map<String, Object>> sync(@Valid @RequestBody(required = false) AdminSymbolSyncRequest request) {
        ExchangeSymbolSyncService.AdminSyncOptions options = new ExchangeSymbolSyncService.AdminSyncOptions(
                request == null ? null : request.getExchanges(),
                request == null ? null : request.getQuoteCurrencies(),
                request == null ? null : request.getLimit());
        return ApiResponse.success(exchangeSymbolSyncService.sync(options));
    }
}
