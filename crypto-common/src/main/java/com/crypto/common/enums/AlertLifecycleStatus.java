package com.crypto.common.enums;

import lombok.Getter;

/**
 * 预警生命周期状态。
 */
@Getter
public enum AlertLifecycleStatus {

    /**
     * 新触发且仍需关注。
     */
    OPEN("OPEN", "待处理"),

    /**
     * 已被用户看到或确认，但底层条件未被明确解除。
     */
    ACKED("ACKED", "已确认"),

    /**
     * 已人工关闭或条件解除。
     */
    RESOLVED("RESOLVED", "已解除");

    private final String code;
    private final String description;

    AlertLifecycleStatus(String code, String description) {
        this.code = code;
        this.description = description;
    }
}
