package com.crypto.collector.service;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CollectorReadinessTest {

    private static final long NOW = 1_800_000_000_000L;

    private static Map<String, Object> leader(int connections, long lastAck) {
        Map<String, Object> status = new HashMap<>();
        status.put("collectorRuntimeActive", true);
        status.put("leadershipEnabled", true);
        status.put("totalConnections", connections);
        status.put("lastKafkaAckAt", lastAck);
        return status;
    }

    @Test
    void leaderWithRecentKafkaAckIsReady() {
        assertThat(CollectorReadiness.evaluate(leader(3, NOW - 5_000), "a", NOW).ready()).isTrue();
    }

    @Test
    void leaderWhoseKafkaWritesStoppedIsNotReady() {
        CollectorReadiness.Result result = CollectorReadiness.evaluate(leader(3, NOW - 121_000), "a", NOW);
        assertThat(result.ready()).isFalse();
        assertThat(result.reason()).startsWith("no-kafka-ack");
    }

    @Test
    void leaderThatNeverWroteIsNotReady() {
        assertThat(CollectorReadiness.evaluate(leader(3, 0), "a", NOW).ready()).isFalse();
    }

    @Test
    void leaderWithoutExchangeConnectionsIsNotReady() {
        assertThat(CollectorReadiness.evaluate(leader(0, NOW), "a", NOW).reason()).isEqualTo("no-exchange-connection");
    }

    @Test
    void standbyIsReadyOnlyWhenAnotherInstanceLeads() {
        Map<String, Object> standby = new HashMap<>();
        standby.put("collectorRuntimeActive", false);
        standby.put("leadershipEnabled", true);
        standby.put("observedLeaderInstanceId", "b");
        assertThat(CollectorReadiness.evaluate(standby, "a", NOW).ready()).isTrue();

        // Redis 停机期间：没有任何实例持有锁，整体并未在采集
        standby.put("observedLeaderInstanceId", "");
        assertThat(CollectorReadiness.evaluate(standby, "a", NOW).reason()).isEqualTo("no-active-leader");
        // 观察到的是自己（锁里残留本实例的旧令牌）也不算有主节点
        standby.put("observedLeaderInstanceId", "a");
        assertThat(CollectorReadiness.evaluate(standby, "a", NOW).ready()).isFalse();
    }
}
