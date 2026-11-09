package com.crypto.api.security;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * 当前登录用户上下文工具
 */
public final class CurrentUserContext {

    private CurrentUserContext() {
    }

    public static AuthContext get() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) {
            return null;
        }
        if (authentication.getDetails() instanceof AuthContext details) {
            return details;
        }
        if (authentication.getPrincipal() instanceof AuthContext principal) {
            return principal;
        }
        return null;
    }

    public static Long tenantIdOrDefault() {
        AuthContext context = get();
        if (context == null || context.getTenantId() == null) {
            return 1L;
        }
        return context.getTenantId();
    }

    public static Long userIdOrNull() {
        AuthContext context = get();
        return context == null ? null : context.getUserId();
    }

    /** 管理员权限和共享资源的可见性均限于当前租户。 */
    public static boolean canAccessTenantResource(Long tenantId, Long ownerId) {
        AuthContext context = get();
        return context != null && context.getUserId() != null && tenantId != null
                && tenantId.equals(context.getTenantId())
                && (context.hasRole("ADMIN") || ownerId == null || ownerId.equals(context.getUserId()));
    }

    /**
     * 返回由认证链确认的用户名，供不可伪造的审计字段使用。
     *
     * @param fallback 认证上下文不可用时的保守回退值
     */
    public static String usernameOrDefault(String fallback) {
        AuthContext context = get();
        if (context != null && context.getUsername() != null && !context.getUsername().isBlank()) {
            return context.getUsername().trim();
        }
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.isAuthenticated()
                && authentication.getName() != null && !authentication.getName().isBlank()
                && !"anonymousUser".equalsIgnoreCase(authentication.getName())) {
            return authentication.getName().trim();
        }
        return fallback;
    }

    public static boolean isAdmin() {
        AuthContext context = get();
        return context != null && context.hasRole("ADMIN");
    }

    public static boolean isOps() {
        AuthContext context = get();
        return context != null && context.hasRole("OPS");
    }

    public static boolean hasRole(String role) {
        AuthContext context = get();
        return context != null && context.hasRole(role);
    }
}
