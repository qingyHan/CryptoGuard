package com.crypto.collector.service;

import java.util.Map;

/**
 * 采集器就绪判定（N-13）。
 *
 * <p>存活（/collector/health）只说明进程在服务；就绪要回答「采集是否真的在发生」：</p>
 * <ul>
 *   <li>主节点：至少一个交易所连接打开，且最近 {@value #MAX_KAFKA_ACK_AGE_MS} ms 内有 Kafka 确认写入；</li>
 *   <li>备节点：观察到另一个实例持有主节点锁时就绪；没有任何主节点时不就绪（整体没有在采集）；</li>
 *   <li>其余（启动中、主节点身份丢失）不就绪。</li>
 * </ul>
 */
public final class CollectorReadiness {

    static final long MAX_KAFKA_ACK_AGE_MS = 120_000L;

    public record Result(boolean ready, String reason) {
    }

    private CollectorReadiness() {
    }

    public static Result evaluate(Map<String, Object> status, String selfInstanceId, long nowMs) {
        boolean runtimeActive = Boolean.TRUE.equals(status.get("collectorRuntimeActive"));
        if (!runtimeActive) {
            boolean leadershipEnabled = Boolean.TRUE.equals(status.get("leadershipEnabled"));
            String observedLeader = String.valueOf(status.getOrDefault("observedLeaderInstanceId", ""));
            if (leadershipEnabled && !observedLeader.isBlank() && !observedLeader.equals(selfInstanceId)) {
                return new Result(true, "standby-with-active-leader");
            }
            return new Result(false, "no-active-leader");
        }
        int connections = ((Number) status.getOrDefault("totalConnections", 0)).intValue();
        if (connections <= 0) {
            return new Result(false, "no-exchange-connection");
        }
        long lastAck = ((Number) status.getOrDefault("lastKafkaAckAt", 0L)).longValue();
        if (lastAck <= 0 || nowMs - lastAck > MAX_KAFKA_ACK_AGE_MS) {
            return new Result(false, "no-kafka-ack-within-" + MAX_KAFKA_ACK_AGE_MS / 1000 + "s");
        }
        return new Result(true, "collecting");
    }
}
