package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import com.crypto.api.config.ModelTimeframes;
import com.crypto.common.analytics.TechnicalFeatureSnapshotFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/** 实时消费资格；历史查询和后验评估不受当前时间限制。 */
@Component
public class LiveFeaturePolicy {
    private final Duration processingDelay;
    private final Clock clock;

    @Autowired
    public LiveFeaturePolicy(ModelProperties properties) {
        this(properties, Clock.systemUTC());
    }

    public LiveFeaturePolicy(ModelProperties properties, Clock clock) {
        this.processingDelay = Duration.ofMillis(properties.getFeatureProcessingDelayMs());
        this.clock = clock;
    }

    LocalDateTime nowUtc() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    boolean isCurrent(String timeframe, LocalDateTime observedAt, LocalDateTime now) {
        Duration period = timeframeDuration(timeframe);
        return period != null && observedAt != null && !observedAt.isAfter(now)
                && Duration.between(observedAt, now)
                        .compareTo(period.plus(processingDelay)) <= 0;
    }

    boolean isCurrent(String timeframe, LocalDateTime observedAt, LocalDateTime closedAt,
            LocalDateTime availableAt, LocalDateTime now) {
        return isCurrent(timeframe, observedAt, now)
                && closedAt != null && !closedAt.isBefore(observedAt)
                && availableAt != null && !availableAt.isBefore(closedAt) && !availableAt.isAfter(now);
    }

    static Duration timeframeDuration(String timeframe) {
        return ModelTimeframes.supports(timeframe)
                ? TechnicalFeatureSnapshotFactory.timeframeDuration(timeframe)
                : null;
    }
}
