package com.crypto.api.dto.auth;

import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * 当前认证用户信息
 */
@Data
@Builder
public class AuthUserProfile {
    private Long userId;
    private Long tenantId;
    private String username;
    private String displayName;
    private String email;
    private List<String> roles;
}

