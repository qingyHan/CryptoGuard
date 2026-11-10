package com.crypto.cognition.logging;

/** 作出决策时的认证归属，可安全传给异步写入任务。 */
public record DecisionPrincipal(long tenantId, long userId) {
    public DecisionPrincipal {
        if (tenantId <= 0 || userId <= 0) {
            throw new IllegalArgumentException("决策身份必须包含有效的租户和用户");
        }
    }
}
