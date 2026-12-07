package com.crypto.flink.sink;

/** ClickHouse DateTime 列使用无符号 32 位 Unix 秒。 */
public final class ClickHouseDateTime {

    private static final long EPOCH_MILLIS_END = (1L << Integer.SIZE) * 1_000L;

    private ClickHouseDateTime() {
    }

    public static boolean contains(Long epochMillis) {
        return epochMillis != null && epochMillis >= 0 && epochMillis < EPOCH_MILLIS_END;
    }
}
