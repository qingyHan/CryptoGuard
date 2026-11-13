package com.crypto.common.market;

import java.math.BigDecimal;

/** 报价资格由事件时刻决定；有效期不随缓存读取或融合计算延长。 */
public record MarketQuotePolicy(long maxAgeMs, long maxFutureSkewMs) {
    public MarketQuotePolicy {
        if (maxAgeMs <= 0 || maxFutureSkewMs < 0) {
            throw new IllegalArgumentException("Quote age must be positive and future skew non-negative");
        }
        if (maxAgeMs > Long.MAX_VALUE - maxFutureSkewMs) {
            throw new IllegalArgumentException("Quote age and future skew exceed the supported time window");
        }
    }

    public Assessment assess(Long eventTime, BigDecimal price, BigDecimal dqScore, long now) {
        if (eventTime == null || eventTime <= 0) {
            return new Assessment(Status.INVALID_TIME, null);
        }
        if (price == null || price.signum() <= 0) {
            return new Assessment(Status.INVALID_PRICE, null);
        }
        if (dqScore == null || dqScore.signum() <= 0 || dqScore.compareTo(BigDecimal.ONE) > 0) {
            return new Assessment(Status.INVALID_QUALITY, null);
        }
        if (eventTime > now && eventTime - now > maxFutureSkewMs) {
            return new Assessment(Status.FUTURE, null);
        }
        final long validUntil;
        try {
            validUntil = Math.addExact(eventTime, maxAgeMs);
        } catch (ArithmeticException overflow) {
            return new Assessment(Status.INVALID_TIME, null);
        }
        return new Assessment(validUntil <= now ? Status.STALE : Status.CURRENT, validUntil);
    }

    public enum Status { CURRENT, INVALID_TIME, INVALID_PRICE, INVALID_QUALITY, FUTURE, STALE }

    public record Assessment(Status status, Long validUntil) {
        public boolean current() {
            return status == Status.CURRENT;
        }
    }
}
