package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.LifecycleJobRunRequest;
import com.crypto.api.dto.LifecyclePolicyUpdateRequest;
import com.crypto.api.entity.DataRetentionPolicy;
import com.crypto.api.entity.LifecycleJobRun;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.security.AuthContext;
import com.crypto.api.security.CurrentUserContext;
import com.crypto.api.service.StorageGovernanceService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;

/**
 * 管理端存储治理接口
 */
@RestController
@RequestMapping("/api/admin")
public class AdminStorageController {

    private final StorageGovernanceService storageGovernanceService;

    public AdminStorageController(StorageGovernanceService storageGovernanceService) {
        this.storageGovernanceService = storageGovernanceService;
    }

    @GetMapping("/storage/overview")
    public ApiResponse<Map<String, Object>> storageOverview() {
        return ApiResponse.success(storageGovernanceService.getStorageOverview());
    }

    @GetMapping("/storage/usage/trend")
    public ApiResponse<List<Map<String, Object>>> usageTrend(@RequestParam(required = false) Integer days) {
        return ApiResponse.success(storageGovernanceService.getStorageUsageTrend(days));
    }

    @GetMapping("/lifecycle/policies")
    public ApiResponse<List<DataRetentionPolicy>> lifecyclePolicies() {
        return ApiResponse.success(storageGovernanceService.listPolicies());
    }

    @PutMapping("/lifecycle/policies/{policyId}")
    public ApiResponse<DataRetentionPolicy> updateLifecyclePolicy(@PathVariable Long policyId,
            @Valid @RequestBody LifecyclePolicyUpdateRequest request) {
        requirePlatformMaintenanceAccess();
        DataRetentionPolicy updated = storageGovernanceService.updatePolicy(
                policyId,
                request == null ? null : request.getTtlDays(),
                request == null ? null : request.getCompressCodec(),
                request == null ? null : request.getArchiveEnabled(),
                request == null ? null : request.getActiveWindow(),
                request == null ? null : request.getEnabled(),
                CurrentUserContext.userIdOrNull());
        if (updated == null) {
            throw BusinessException.notFound("生命周期策略");
        }
        return ApiResponse.success(updated);
    }

    @PostMapping("/lifecycle/jobs/run")
    public ApiResponse<LifecycleJobRun> runLifecycleJob(@Valid @RequestBody(required = false) LifecycleJobRunRequest request) {
        requirePlatformMaintenanceAccess();
        LifecycleJobRun run = storageGovernanceService.triggerLifecycleJob(
                request == null ? null : request.getJobType(),
                "manual",
                CurrentUserContext.userIdOrNull(),
                request != null && Boolean.TRUE.equals(request.getForce()),
                request != null && Boolean.TRUE.equals(request.getDryRun()));
        return ApiResponse.success(run);
    }

    private void requirePlatformMaintenanceAccess() {
        AuthContext context = CurrentUserContext.get();
        if (context == null) {
            return;
        }
        if (CurrentUserContext.isOps()) {
            return;
        }
        if (CurrentUserContext.isAdmin() && Long.valueOf(1L).equals(context.getTenantId())) {
            return;
        }
        throw BusinessException.forbidden("仅平台运维或默认平台租户管理员可执行全局生命周期变更与清理");
    }

    @GetMapping("/lifecycle/jobs/{jobId}")
    public ApiResponse<LifecycleJobRun> lifecycleJobDetail(@PathVariable String jobId) {
        LifecycleJobRun run = storageGovernanceService.getJob(jobId);
        if (run == null) {
            throw BusinessException.notFound("生命周期作业");
        }
        return ApiResponse.success(run);
    }
}
