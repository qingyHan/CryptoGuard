package com.crypto.api.security;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.List;

/**
 * 当前认证上下文
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AuthContext implements Serializable {

    private static final long serialVersionUID = 1L;

    private Long userId;
    private Long tenantId;
    private String username;
    private List<String> roles;

    public boolean hasRole(String role) {
        if (roles == null || role == null || role.isBlank()) {
            return false;
        }
        String normalized = role.startsWith("ROLE_") ? role : "ROLE_" + role.toUpperCase();
        return roles.stream().anyMatch(r -> normalized.equalsIgnoreCase(r));
    }
}

