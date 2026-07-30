package com.crypto.cognition.port.outbound;

/**
 * 协调认知后台任务，不让认知模块依赖具体的分布式锁或部署技术。
 */
@FunctionalInterface
public interface ScheduledTaskCoordinator {

    /**
     * 仅在当前实例获得执行权时运行具有幂等名称的后台任务。
     *
     * @param taskName 所有副本共享的稳定逻辑任务名
     * @param action 任务主体
     * @return 实际执行返回 true，被其他副本或时间窗占用返回 false
     */
    boolean run(String taskName, Runnable action);
}
