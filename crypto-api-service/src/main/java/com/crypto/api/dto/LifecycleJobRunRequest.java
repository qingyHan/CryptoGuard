package com.crypto.api.dto;

import lombok.Data;

/**
 * 生命周期作业触发请求
 */
@Data
public class LifecycleJobRunRequest {

    /**
     * 默认执行 RETENTION_CYCLE
     */
    private String jobType;

    /**
     * 是否强制执行（忽略当日去重）
     */
    private Boolean force;

    /**
     * 仅演练，不执行删除
     */
    private Boolean dryRun;
}

