package com.crypto.api.dto.auth;

import lombok.Builder;
import lombok.Data;

/**
 * 认证令牌响应
 */
@Data
@Builder
public class AuthTokenResponse {
    private String accessToken;
    private String refreshToken;
    private String tokenType;
    private long expiresIn;
    private AuthUserProfile user;
}

