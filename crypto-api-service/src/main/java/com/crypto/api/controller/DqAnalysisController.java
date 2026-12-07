package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.security.CurrentUserContext;
import com.crypto.api.service.DqAnalysisService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/analysis")
public class DqAnalysisController {

    private final DqAnalysisService analysis;

    public DqAnalysisController(DqAnalysisService analysis) {
        this.analysis = analysis;
    }

    @GetMapping("/quality-report")
    public ApiResponse<Map<String, Object>> qualityReport(@RequestParam(defaultValue = "120") int limit) {
        return ApiResponse.success(analysis.qualityReport(limit, canViewOperatorDetails()));
    }

    @GetMapping("/dq/quarantine")
    public ApiResponse<Map<String, Object>> quarantine(
            @RequestParam(required = false) String symbol,
            @RequestParam(required = false) String exchange,
            @RequestParam(required = false) String reasonCode,
            @RequestParam(defaultValue = "120") int limit) {
        return ApiResponse.success(analysis.quarantine(symbol, exchange, reasonCode, limit, canViewOperatorDetails()));
    }

    private static boolean canViewOperatorDetails() {
        return CurrentUserContext.isAdmin() || CurrentUserContext.isOps();
    }
}
