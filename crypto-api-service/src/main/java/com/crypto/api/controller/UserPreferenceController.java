package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.UserCustomSymbolRequest;
import com.crypto.api.dto.UserSymbolPreferenceUpdateRequest;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.security.CurrentUserContext;
import com.crypto.api.service.SymbolConfigService;
import com.crypto.api.service.UserSymbolPreferenceService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 用户偏好配置接口
 */
@RestController
@RequestMapping({"/api/user/preferences", "/api/v2/user/preferences"})
public class UserPreferenceController {

    private final UserSymbolPreferenceService userSymbolPreferenceService;
    private final SymbolConfigService symbolConfigService;

    public UserPreferenceController(UserSymbolPreferenceService userSymbolPreferenceService,
            SymbolConfigService symbolConfigService) {
        this.userSymbolPreferenceService = userSymbolPreferenceService;
        this.symbolConfigService = symbolConfigService;
    }

    @GetMapping("/symbols")
    public ApiResponse<Map<String, Object>> getSymbolsPreference() {
        Long userId = CurrentUserContext.userIdOrNull();
        if (userId == null) {
            throw BusinessException.unauthenticated("Unauthorized");
        }
        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        return ApiResponse.success(userSymbolPreferenceService.getUserSymbolPreferenceView(tenantId, userId));
    }

    @PutMapping("/symbols")
    public ApiResponse<Map<String, Object>> updateSymbolsPreference(@Valid @RequestBody UserSymbolPreferenceUpdateRequest req) {
        Long userId = CurrentUserContext.userIdOrNull();
        if (userId == null) {
            throw BusinessException.unauthenticated("Unauthorized");
        }
        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        try {
            List<String> selected = userSymbolPreferenceService.replaceUserSymbols(
                    tenantId,
                    userId,
                    req == null ? List.of() : req.getSymbols());
            return ApiResponse.success(Map.of("selectedSymbols", selected));
        } catch (IllegalArgumentException ex) {
            throw BusinessException.badRequest(ex.getMessage());
        }
    }

    @PostMapping("/symbols/custom")
    public ApiResponse<Map<String, Object>> addCustomSymbol(@Valid @RequestBody UserCustomSymbolRequest req) {
        Long userId = CurrentUserContext.userIdOrNull();
        if (userId == null) {
            throw BusinessException.unauthenticated("Unauthorized");
        }
        if (req == null || req.getSymbol() == null || req.getSymbol().isBlank()) {
            throw BusinessException.badRequest("symbol 不能为空");
        }
        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        try {
            return ApiResponse.success(userSymbolPreferenceService.addCustomSymbol(
                    tenantId,
                    userId,
                    req.getSymbol(),
                    req.getQuoteCurrency()));
        } catch (IllegalArgumentException ex) {
            throw BusinessException.badRequest(ex.getMessage());
        }
    }

    @GetMapping("/symbols/quote-currencies")
    public ApiResponse<List<Map<String, Object>>> getSupportedQuoteCurrencies() {
        return ApiResponse.success(symbolConfigService.getSupportedQuoteCurrencies(true));
    }
}
