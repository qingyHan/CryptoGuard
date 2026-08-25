package com.crypto.flink.function;

import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

class KlineWindowBoundaryFunctionTest {

    @Test
    void sparseWindowMustUseCanonicalWindowBoundaries() {
        long windowStart = 1_710_000_000_000L;
        long windowEnd = windowStart + Duration.ofMinutes(5).toMillis();
        KlineData sparseAggregate = KlineData.builder()
                .symbol("BTC-USDT")
                .openTime(DateTimeUtil.timestampToUtcDateTime(windowStart + Duration.ofMinutes(1).toMillis()))
                .closeTime(DateTimeUtil.timestampToUtcDateTime(windowEnd - Duration.ofMinutes(1).toMillis()))
                .build();

        KlineData result = KlineWindowBoundaryFunction.applyBoundary(
                sparseAggregate,
                windowStart,
                windowEnd);

        assertEquals(DateTimeUtil.timestampToUtcDateTime(windowStart), result.getOpenTime());
        assertEquals(DateTimeUtil.timestampToUtcDateTime(windowEnd - 1L), result.getCloseTime());
    }
}
