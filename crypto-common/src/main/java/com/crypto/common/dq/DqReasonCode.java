package com.crypto.common.dq;

import java.util.Locale;
import java.util.Optional;

/**
 * 数据质量隔离原因的跨模块稳定契约。
 *
 * <p>Kafka 中统一写入枚举名（大写下划线）；读取时兼容历史的小写值，避免生产者、
 * Flink 诊断作业与 AI Sidecar 各自维护一套字符串常量。</p>
 */
public enum DqReasonCode {
    CLOCK_SKEW(Category.CLOCK_SKEW),
    LATENCY_SPIKE(Category.LATENCY_SPIKE),
    SEQ_GAP(Category.SEQ_GAP),
    LOW_DQ_SCORE(Category.LOW_DQ_SCORE),
    INVALID_SYMBOL(Category.INVALID_PAYLOAD),
    INVALID_SOURCE_IDENTITY(Category.INVALID_PAYLOAD),
    INVALID_PRICE(Category.INVALID_PAYLOAD),
    INVALID_QUANTITY(Category.INVALID_PAYLOAD),
    INVALID_EVENT_TIME(Category.INVALID_PAYLOAD),
    INVALID_TRADE_TIME(Category.INVALID_PAYLOAD),
    INVALID_LATENCY(Category.INVALID_PAYLOAD),
    INVALID_DQ_SCORE(Category.INVALID_PAYLOAD),
    INVALID_DECIMAL_RANGE(Category.INVALID_PAYLOAD),
    INVALID_DECIMAL_SCALE(Category.INVALID_PAYLOAD);

    private final Category category;

    DqReasonCode(Category category) {
        this.category = category;
    }

    public Category category() {
        return category;
    }

    public String wireCode() {
        return name();
    }

    public static Optional<DqReasonCode> fromWireCode(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        String normalized = value.trim().replace('-', '_').toUpperCase(Locale.ROOT);
        try {
            return Optional.of(valueOf(normalized));
        } catch (IllegalArgumentException ignored) {
            return Optional.empty();
        }
    }

    public enum Category {
        CLOCK_SKEW,
        LATENCY_SPIKE,
        SEQ_GAP,
        LOW_DQ_SCORE,
        INVALID_PAYLOAD
    }
}
