package com.crypto.flink.sink;

import com.crypto.common.entity.DqSuspectEvent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrustDeviationRedisSinkTest {

    @Test
    void 有效事件应编码事件时间和偏离倍数() {
        DqSuspectEvent event = event();

        assertTrue(TrustDeviationRedisSink.isValid(event));
        assertEquals("1780000000000|3.5", TrustDeviationRedisSink.encodeSignal(event));
    }

    @Test
    void 非有限偏离倍数不得进入热状态() {
        DqSuspectEvent event = event();
        event.setDeviationSigma(Double.NaN);

        assertFalse(TrustDeviationRedisSink.isValid(event));
        assertThrows(IllegalArgumentException.class, () -> TrustDeviationRedisSink.encodeSignal(event));
    }

    private static DqSuspectEvent event() {
        return DqSuspectEvent.builder()
                .eventId("suspect-1")
                .timestamp(1_780_000_000_000L)
                .symbol("BTC-USDT")
                .suspectSource("binance")
                .deviationSigma(3.5)
                .build();
    }
}
