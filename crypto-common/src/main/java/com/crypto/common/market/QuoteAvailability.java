package com.crypto.common.market;

/** 没有合格报价与价格数值分别表达，不能用零价格替代不可用状态。 */
public enum QuoteAvailability {
    AVAILABLE, UNAVAILABLE;

    public static QuoteAvailability fromWire(Object value) {
        if (value instanceof QuoteAvailability availability) return availability;
        return AVAILABLE.name().equals(value) ? AVAILABLE : UNAVAILABLE;
    }

    public boolean currentUntil(java.time.Instant validUntil, java.time.Instant now) {
        return this == AVAILABLE && validUntil != null && validUntil.isAfter(now);
    }
}
