package com.crypto.collector.service;

/**
 * 主备角色转变及状态流转回调监听器
 *
 * @author Qingyang Han
 * @since 2.2.0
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
