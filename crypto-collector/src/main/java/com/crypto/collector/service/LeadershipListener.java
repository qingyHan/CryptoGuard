package com.crypto.collector.service;

/**
 * 主备角色转变及状态流转回调监听器
 * 所有回调在租约协调线程执行，必须快速返回；连接、关闭和自愈等阻塞操作由监听方异步串行协调。
 *
 */
public interface LeadershipListener {
    /**
     * 抢占到主节点锁，驱动运行时启动
     *
     * @param reason 获得 Leader 的原因
     */
    void onLeadershipAcquired(String reason);

    /**
     * 锁续约失败或被主动释放，驱动运行时安全下线
     *
     * @param reason 失去 Leader 的原因
     */
    void onLeadershipLost(String reason);

    /**
     * 持有 Leader 期间每次续约成功的心跳回调（自愈钩子）。
     * <p>
     * 用途：{@code onLeadershipAcquired} 仅在抢锁那一刻触发一次；若彼时运行时启动
     * 失败/部分失败（如网络抖动），续约路径不会再次回调 acquired，导致「是 Leader
     * 却不采集」的永久卡死（假健康）。本心跳让监听器每个续约周期自检运行时是否健康，
     * 不健康则幂等地重新拉起，保证最终一致地恢复采集。
     * </p>
     */
    default void onLeadershipHeartbeat() {
        // 默认空实现：旧监听器无需改动
    }

    /**
     * 主备详细状态指标流转通知（供 DataCollectorService 状态镜像及 ConnectionStatus REST 返回）
     */
    void onLeadershipStatusChanged(
            String status,
            String reason,
            boolean active,
            String observedLeaderInstanceId,
            String observedLeaderRunId,
            long lastRenewAtMs,
            long lastTransitionAtMs
    );
}
