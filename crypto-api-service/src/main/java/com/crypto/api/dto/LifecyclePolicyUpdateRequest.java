package com.crypto.api.dto;

import lombok.Data;

/**
 * 生命周期策略更新请求
 */
@Data
public class LifecyclePolicyUpdateRequest {

    private Integer ttlDays;

    private String compressCodec;

    private Boolean archiveEnabled;

    private String activeWindow;

    private Boolean enabled;
}

