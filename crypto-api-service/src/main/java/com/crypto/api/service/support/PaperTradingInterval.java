package com.crypto.api.service.support;

import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;

import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;

/** 账户使用固定 UTC 时间桶；实时请求不能另选一种时间尺度推进同一账户。 */
public enum PaperTradingInterval {
    ONE_MINUTE("1m", Duration.ofMinutes(1)),
    FIVE_MINUTES("5m", Duration.ofMinutes(5)),
    FIFTEEN_MINUTES("15m", Duration.ofMinutes(15)),
    THIRTY_MINUTES("30m", Duration.ofMinutes(30)),
    ONE_HOUR("1h", Duration.ofHours(1)),
    FOUR_HOURS("4h", Duration.ofHours(4)),
    ONE_DAY("1d", Duration.ofDays(1));

    private final String value;
    private final long millis;

    PaperTradingInterval(String value, Duration duration) {
        this.value = value;
        this.millis = duration.toMillis();
    }

    public String value() {
        return value;
    }

    public long millis() {
        return millis;
    }

    public long latestClosedOpen(long at) {
        return Math.floorDiv(at, millis) * millis - millis;
    }

    public boolean isAligned(long at) {
        return Math.floorMod(at, millis) == 0;
    }

    public static PaperTradingInterval parse(String input) {
        String value = input == null || input.isBlank() ? "1m" : input.trim().toLowerCase(Locale.ROOT);
        return Arrays.stream(values()).filter(interval -> interval.value.equals(value)).findFirst()
                .orElseThrow(() -> new BusinessException(BizCode.BACKTEST_PARAM_INVALID,
                        "unsupported paper trading interval: " + value));
    }
}
