package com.crypto.api.service;

import com.crypto.api.entity.StrategyConfig;
import com.fasterxml.jackson.annotation.JsonFormat;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/** 最近一轮策略判定，随 API 单活进程更替而失效。 */
@Component
public final class StrategyEvaluationObservations {

    // 允许 10 秒调度与执行保护窗之间的抖动，远短于默认 Redis 调度租约（15 分钟）。
    private static final Duration FRESHNESS = Duration.ofMillis(3 * StrategyMonitorService.SCHEDULE_INTERVAL_MS);
    private final Clock clock;
    private volatile Map<Key, Observation> latest = Map.of();

    public StrategyEvaluationObservations() {
        this(Clock.systemUTC());
    }

    StrategyEvaluationObservations(Clock clock) {
        this.clock = clock;
    }

    Instant now() {
        return clock.instant();
    }

    void publish(Map<Key, Observation> observed) {
        latest = Map.copyOf(observed);
    }

    /** 列表获取一次快照，避免响应混入不同调度轮次。 */
    public Snapshot snapshot() {
        return new Snapshot(latest, now());
    }

    /** 只接受访问权限已由策略查询确认的实体。没有可用观察时返回 null。 */
    public Observation latestFor(StrategyConfig strategy) {
        return snapshot().latestFor(strategy);
    }

    public static final class Snapshot {
        private final Map<Key, Observation> observations;
        private final Instant readAt;

        private Snapshot(Map<Key, Observation> observations, Instant readAt) {
            this.observations = observations;
            this.readAt = readAt;
        }

        public Observation latestFor(StrategyConfig strategy) {
            if (!Boolean.TRUE.equals(strategy.getEnabled()) || strategy.getTenantId() == null || strategy.getId() == null) {
                return null;
            }
            Observation observation = observations.get(Key.of(strategy));
            return observation != null && !readAt.isBefore(observation.observedAt())
                    && readAt.isBefore(observation.validUntil()) ? observation : null;
        }
    }

    record Key(Long tenantId, Long strategyId, Integer version) {
        static Key of(StrategyConfig strategy) {
            return new Key(strategy.getTenantId(), strategy.getId(), strategy.getVersion());
        }
    }

    public enum Status {
        EVALUATED, PARTIALLY_EVALUATED, NOT_EVALUATED
    }

    public enum Reason {
        MISSING_QUOTE, QUOTE_STORE_UNAVAILABLE, KLINE_INSUFFICIENT, KLINE_QUERY_FAILED,
        PRICE_HISTORY_WARMUP, COOLDOWN, TARGET_NOT_COLLECTED, INVALID_PARAMETERS, EVALUATION_FAILED
    }

    public record Observation(
            Status status,
            @JsonFormat(shape = JsonFormat.Shape.STRING) Instant observedAt,
            @JsonFormat(shape = JsonFormat.Shape.STRING) Instant validUntil,
            int targetCount,
            int evaluatedTargetCount,
            Map<Reason, Integer> reasons) {

        public Observation {
            reasons = Map.copyOf(reasons);
        }

        static Observation of(Instant observedAt, int targetCount, int evaluatedTargetCount,
                Map<Reason, Integer> reasons) {
            Status status = evaluatedTargetCount == 0 ? Status.NOT_EVALUATED
                    : evaluatedTargetCount == targetCount ? Status.EVALUATED : Status.PARTIALLY_EVALUATED;
            return new Observation(status, observedAt, observedAt.plus(FRESHNESS), targetCount, evaluatedTargetCount, reasons);
        }
    }
}
