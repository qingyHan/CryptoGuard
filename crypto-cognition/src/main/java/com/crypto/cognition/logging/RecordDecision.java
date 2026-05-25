package com.crypto.cognition.logging;

import java.lang.annotation.*;

/**
 * 决策行为日志记录注解。
 * <p>
 * 用于标记控制器或服务层方法，自动拦截并记录用户决策行为至 MySQL 数据库。
 * </p>
 *
 * @author Qingyang Han
 * @author Antigravity
 * @since 1.0.0
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface RecordDecision {

    /**
     * 决策行为类型，例如 "CEP_CHANGE"、"SIGNAL_VERDICT"、"REPLAY_RUN"
     *
     * @return 行为类型字符串
     */
    String actionType();
}
