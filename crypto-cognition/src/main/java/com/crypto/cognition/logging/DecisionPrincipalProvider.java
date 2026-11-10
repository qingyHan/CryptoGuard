package com.crypto.cognition.logging;

/** 提供当前调用方身份的端口，认知模块不依赖具体 Web/Security 实现。 */
@FunctionalInterface
public interface DecisionPrincipalProvider {

    /** @return 当前已认证用户及其租户，缺少有效身份时返回 {@code null} */
    DecisionPrincipal currentPrincipal();
}
