package com.crypto.api.dto.auth;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Builder;
import lombok.Data;

/**
 * 认证令牌响应
 */
@Data
@Builder
public class AuthTokenResponse {
    private String accessToken;
    /** 刷新令牌只供认证控制器写入 HttpOnly Cookie，不再回传到 JSON。 */
    @JsonIgnore
    private String refreshToken;
    private String tokenType;
    private long expiresIn;
    private AuthUserProfile user;
}
