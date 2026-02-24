package com.crypto.api.dto.auth;

import lombok.Data;

/**
 * 刷新令牌请求
 */
@Data
public class RefreshRequest {
    private String refreshToken;
}

