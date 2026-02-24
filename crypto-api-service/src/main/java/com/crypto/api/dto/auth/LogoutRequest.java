package com.crypto.api.dto.auth;

import lombok.Data;

/**
 * 登出请求
 */
@Data
public class LogoutRequest {
    /**
     * 可选。优先吊销该 refresh token
     */
    private String refreshToken;
}

