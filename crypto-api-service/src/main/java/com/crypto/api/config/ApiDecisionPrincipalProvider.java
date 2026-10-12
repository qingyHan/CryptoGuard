package com.crypto.api.config;

import com.crypto.api.security.CurrentUserContext;
import com.crypto.cognition.logging.DecisionPrincipalProvider;
import org.springframework.stereotype.Component;

/** 将 API 认证上下文适配为认知模块的决策身份端口。 */
@Component
public class ApiDecisionPrincipalProvider implements DecisionPrincipalProvider {

    @Override
    public Long currentUserId() {
        return CurrentUserContext.userIdOrNull();
    }
}
