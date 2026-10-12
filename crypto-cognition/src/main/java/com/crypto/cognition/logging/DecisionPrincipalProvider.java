package com.crypto.cognition.logging;

/** 提供当前调用方身份的端口，认知模块不依赖具体 Web/Security 实现。 */
@FunctionalInterface
public interface DecisionPrincipalProvider {

    /** @return 已认证用户 ID；系统任务没有用户时返回 {@code null} */
    Long currentUserId();
}
