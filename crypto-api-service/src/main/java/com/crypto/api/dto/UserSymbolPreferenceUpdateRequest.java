package com.crypto.api.dto;

import lombok.Data;

import java.util.List;

/**
 * 用户交易对偏好更新请求
 */
@Data
public class UserSymbolPreferenceUpdateRequest {
    private List<String> symbols;
}
