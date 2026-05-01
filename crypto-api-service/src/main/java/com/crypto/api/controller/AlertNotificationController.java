package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.security.CurrentUserContext;
import com.crypto.api.service.AlertNotificationRoutingService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Alert notification routing and delivery APIs.
 */
@RestController
@RequestMapping("/api/alerts/notifications")
public class AlertNotificationController {

    private final AlertNotificationRoutingService notificationRoutingService;

    public AlertNotificationController(AlertNotificationRoutingService notificationRoutingService) {
        this.notificationRoutingService = notificationRoutingService;
    }

    @GetMapping("/overview")
    public ApiResponse<Map<String, Object>> overview(@RequestParam(defaultValue = "20") int limit) {
        Long userId = CurrentUserContext.userIdOrNull();
        if (userId == null) {
            throw BusinessException.unauthenticated("Unauthorized");
        }
        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        return ApiResponse.success(notificationRoutingService.getNotificationOverview(tenantId, userId, limit));
    }

    @PutMapping("/{id}/read")
    public ApiResponse<Void> markDeliveryRead(@PathVariable Long id) {
        Long userId = CurrentUserContext.userIdOrNull();
        if (userId == null) {
            throw BusinessException.unauthenticated("Unauthorized");
        }
        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        boolean updated = notificationRoutingService.markDeliveryRead(tenantId, userId, id);
        if (updated) {
            return ApiResponse.success("Notification marked as read", null);
        }
        throw BusinessException.notFound("通知记录");
    }

    @PostMapping("/retry-failed")
    public ApiResponse<Map<String, Object>> retryFailed(@RequestParam(defaultValue = "20") int limit) {
        Long userId = CurrentUserContext.userIdOrNull();
        if (userId == null) {
            throw BusinessException.unauthenticated("Unauthorized");
        }
        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        return ApiResponse.success(notificationRoutingService.retryFailedDeliveries(tenantId, userId, limit));
    }
}
