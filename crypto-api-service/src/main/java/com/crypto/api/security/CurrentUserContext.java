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
