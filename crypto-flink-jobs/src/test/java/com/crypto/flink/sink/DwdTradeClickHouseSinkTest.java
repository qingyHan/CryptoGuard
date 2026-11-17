package com.crypto.flink.sink;

import com.crypto.common.entity.TradeEvent;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class DwdTradeClickHouseSinkTest {

    @Test
    void blankEventIdFallsBackToStableIdentity() {
        TradeEvent event = TradeEvent.builder()
                .eventId(" ")
                .sourceExchange("OKX")
                .sourceSymbol("BTC-USDT")
                .symbol("BTC-USDT")
                .tradeTime(1_710_000_000_000L)
                .eventTime(1_710_000_000_000L)
                .price(new BigDecimal("65000.12"))
                .quantity(new BigDecimal("0.05"))
                .isBuyerMaker(Boolean.FALSE)
                .build();

        String storedId = DwdTradeClickHouseSink.eventIdForStorage(event);

        assertFalse(storedId.isBlank());
        assertEquals(TradeEvent.stableEventId(event), storedId);
    }

    @Test
    void nonBlankEventIdIsPreserved() {
        TradeEvent event = TradeEvent.builder().eventId("exchange-native-id").build();

        assertEquals("exchange-native-id", DwdTradeClickHouseSink.eventIdForStorage(event));
    }

    @Test
    void tradeIdForStoragePreservesNonNumericSourceTradeId() {
        TradeEvent bybitTrade = TradeEvent.builder()
                .sourceExchange("BYBIT")
                .sourceTradeId("20f43950-d8dd-5b31-9112-a178eb6023af")
                .build();

        assertEquals("20f43950-d8dd-5b31-9112-a178eb6023af", DwdTradeClickHouseSink.tradeIdForStorage(bybitTrade));
    }
}
