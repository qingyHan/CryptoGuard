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

    /** 兼容独立认知模块测试与非 Web 宿主。 */
    public DecisionJournalAspect(DecisionJournalService decisionJournalService, ObjectMapper objectMapper) {
        this(decisionJournalService, objectMapper, null);
    }

    @Pointcut("@annotation(recordDecision)")
    public void recordDecisionPointcut(RecordDecision recordDecision) {}

    @AfterReturning(value = "recordDecisionPointcut(recordDecision)", returning = "result")
    public void doAfterReturning(JoinPoint joinPoint, RecordDecision recordDecision, Object result) {
        try {
            String actionType = recordDecision.actionType();
            Object[] args = joinPoint.getArgs();

            DecisionPrincipalProvider principal = principalProvider == null
                    ? null : principalProvider.getIfAvailable();
            Long userId = principal == null ? DecisionJournalService.SYSTEM_USER_ID : principal.currentUserId();
            if (userId == null) {
                userId = DecisionJournalService.SYSTEM_USER_ID;
            }
            String actionDetail = "";
            String featureSnapshot = "";

            // 解析方法入参，提取细节和可能的 userId
            Map<String, Object> details = new HashMap<>();
            for (Object arg : args) {
                if (arg == null) {
                    continue;
                }
                String className = arg.getClass().getSimpleName();
                details.put(className, arg);

                // 尝试反射获取 userId
                try {
                    java.lang.reflect.Method getUserIdMethod = arg.getClass().getMethod("getUserId");
                    Object uid = getUserIdMethod.invoke(arg);
                    if (uid instanceof Long) {
                        userId = (Long) uid;
                    } else if (uid instanceof Integer) {
                        userId = ((Integer) uid).longValue();
                    }
                } catch (NoSuchMethodException ignored) {
                    // 该参数对象没有 getUserId 方法
                }
            }

            actionDetail = objectMapper.writeValueAsString(details);

            // 将方法返回结果（即生成的规则、重放结果、成功响应等）作为特征快照序列化
            if (result != null) {
                featureSnapshot = objectMapper.writeValueAsString(result);
            }

            // 异步记录至 MySQL
            decisionJournalService.recordAsync(userId, actionType, actionDetail, featureSnapshot);
        } catch (Exception e) {
            log.warn("DecisionJournalAspect AOP 拦截记录决策日志失败（不影响主交易流程）: {}", e.getMessage());
        }
    }
}
