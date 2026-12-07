package com.crypto.api.security;

import java.util.Locale;

/** 认证与离线订阅共用规范角色编码；编码不受宿主区域设置影响。 */
public final class RoleCodes {
    private static final String PREFIX = "ROLE_";

    private RoleCodes() { }

    public static String normalize(String roleCode) {
        if (roleCode == null || roleCode.isBlank()) return "ROLE_USER";
        String canonical = roleCode.trim().toUpperCase(Locale.ROOT);
        return canonical.startsWith(PREFIX) ? canonical : PREFIX + canonical;
    }
}
