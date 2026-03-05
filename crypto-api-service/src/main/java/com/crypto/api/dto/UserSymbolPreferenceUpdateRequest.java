package com.crypto.api.dto;

import jakarta.validation.constraints.NotEmpty;
import lombok.Data;

import java.util.List;

/**
 * 用户交易对偏好更新请求
 */
@Data
public class UserSymbolPreferenceUpdateRequest {
    @NotEmpty(message = "交易对列表不能为空")
    private List<String> symbols;
}
