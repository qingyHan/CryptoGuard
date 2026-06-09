package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.entity.RiskExecutionConfig;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.security.CurrentUserContext;
import com.crypto.api.service.risk.RiskConfigService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Realtime execution risk configuration APIs.
 */
@RestController
@RequestMapping({"/api/risk/configs", "/api/v2/risk/configs"})
public class RiskConfigController {

    private final RiskConfigService riskConfigService;

    public RiskConfigController(RiskConfigService riskConfigService) {
        this.riskConfigService = riskConfigService;
    }

    @GetMapping
    public ApiResponse<List<RiskExecutionConfig>> listConfigs() {
        Long userId = CurrentUserContext.userIdOrNull();
        if (userId == null) {
            throw BusinessException.unauthenticated("Unauthorized");
        }
        return ApiResponse.success(riskConfigService.listConfigs(CurrentUserContext.tenantIdOrDefault(), userId));
    }

    @PostMapping
    public ApiResponse<RiskExecutionConfig> saveConfig(@RequestBody Map<String, Object> request) {
        Long userId = CurrentUserContext.userIdOrNull();
        if (userId == null) {
            throw BusinessException.unauthenticated("Unauthorized");
        }
        return ApiResponse.success(riskConfigService.saveConfig(
                CurrentUserContext.tenantIdOrDefault(),
                userId,
                request,
                canManageTenantScope()));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> deleteConfig(@PathVariable Long id) {
        Long userId = CurrentUserContext.userIdOrNull();
        if (userId == null) {
            throw BusinessException.unauthenticated("Unauthorized");
        }
        if (riskConfigService.deleteConfig(CurrentUserContext.tenantIdOrDefault(), userId, id, canManageTenantScope())) {
            return ApiResponse.success("Risk config deleted", null);
        }
        throw BusinessException.notFound("风控配置");
    }

    private boolean canManageTenantScope() {
        return CurrentUserContext.isAdmin() || CurrentUserContext.isOps();
    }
}
