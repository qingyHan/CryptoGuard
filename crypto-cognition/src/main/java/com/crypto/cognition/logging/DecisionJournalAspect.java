package com.crypto.cognition.logging;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.JoinPoint;
import org.aspectj.lang.annotation.AfterReturning;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Pointcut;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * 决策行为日志记录 AOP 切面。
 * <p>
 * 自动拦截被 {@link RecordDecision} 注解标记的方法，
 * 异步且不干扰主流程地将决策动作和相关特征快照记录至 MySQL 数据库。
 * </p>
 *
 */
@Aspect
@Component
@Slf4j
public class DecisionJournalAspect {

    private final DecisionJournalService decisionJournalService;
    private final ObjectMapper objectMapper;
    private final ObjectProvider<DecisionPrincipalProvider> principalProvider;

    @Autowired
    public DecisionJournalAspect(
            DecisionJournalService decisionJournalService,
            ObjectMapper objectMapper,
            ObjectProvider<DecisionPrincipalProvider> principalProvider) {
        this.decisionJournalService = decisionJournalService;
        this.objectMapper = objectMapper;
        this.principalProvider = principalProvider;
    }

    @Pointcut("@annotation(recordDecision)")
    public void recordDecisionPointcut(RecordDecision recordDecision) {}

    @AfterReturning(value = "recordDecisionPointcut(recordDecision)", returning = "result")
    public void doAfterReturning(JoinPoint joinPoint, RecordDecision recordDecision, Object result) {
        try {
            DecisionPrincipalProvider provider = principalProvider.getIfAvailable();
            DecisionPrincipal principal = provider == null ? null : provider.currentPrincipal();
            if (principal == null) {
                log.warn("决策日志缺少认证归属: actionType={}", recordDecision.actionType());
                return;
            }
            Map<String, Object> details = new HashMap<>();
            for (Object arg : joinPoint.getArgs()) {
                if (arg != null) {
                    details.put(arg.getClass().getSimpleName(), arg);
                }
            }

            String actionDetail = objectMapper.writeValueAsString(details);
            String featureSnapshot = result == null ? "" : objectMapper.writeValueAsString(result);
            decisionJournalService.recordAsync(principal, recordDecision.actionType(), actionDetail, featureSnapshot);
        } catch (Exception e) {
            log.warn("决策日志采集失败: actionType={}, failureType={}",
                    recordDecision.actionType(), e.getClass().getSimpleName());
        }
    }
}
