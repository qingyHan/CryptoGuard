package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.UserSymbolPreferenceUpdateRequest;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.security.CurrentUserContext;
import com.crypto.api.service.UserSymbolPreferenceService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 用户交易对自定义接口。统一使用无版本路径（接口已彻底移除 v1/v2 版本前缀）。
 */
@RestController
@RequestMapping("/api/user/symbols")
public class UserSymbolController {

    private final UserSymbolPreferenceService userSymbolPreferenceService;

    public UserSymbolController(UserSymbolPreferenceService userSymbolPreferenceService) {
        this.userSymbolPreferenceService = userSymbolPreferenceService;
    }

    @GetMapping
    public ApiResponse<Map<String, Object>> list() {
        Long userId = CurrentUserContext.userIdOrNull();
        if (userId == null) {
            throw BusinessException.unauthenticated("Unauthorized");
        }
        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        return ApiResponse.success(userSymbolPreferenceService.getUserSymbolPreferenceView(tenantId, userId));
    }

    @PutMapping
    public ApiResponse<Map<String, Object>> update(@Valid @RequestBody UserSymbolPreferenceUpdateRequest request) {
        Long userId = CurrentUserContext.userIdOrNull();
        if (userId == null) {
            throw BusinessException.unauthenticated("Unauthorized");
        }
        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        try {
            List<String> selected = userSymbolPreferenceService.replaceUserSymbols(
                    tenantId,
                    userId,
                    request == null ? List.of() : request.getSymbols());
            return ApiResponse.success(Map.of("selectedSymbols", selected));
        } catch (IllegalArgumentException ex) {
            throw BusinessException.badRequest(ex.getMessage());
        }
    }
}
