package com.crypto.flink.job;

import com.crypto.common.entity.DqRejectedTradeEvent;
import com.crypto.common.entity.TradeEvent;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DwdEtlJobTest {

    @Test
    void classifyForQuarantineShouldPassHealthyTrade() {
        TradeEvent event = validTradeEvent()
                .dqScore(new BigDecimal("0.91"))
                .build();

        DqRejectedTradeEvent rejected = DwdEtlJob.classifyForQuarantine(event);

        assertNull(rejected);
    }

    @Test
    void classifyForQuarantineShouldRejectLowDqScore() {
        TradeEvent event = validTradeEvent()
                .dqScore(new BigDecimal("0.42"))
                .build();

        DqRejectedTradeEvent rejected = DwdEtlJob.classifyForQuarantine(event);

        assertNotNull(rejected);
        assertEquals("LOW_DQ_SCORE", rejected.getReasonCode());
        assertEquals("BTC-USDT", rejected.getStdSymbol());
        assertTrue(rejected.getReasonDetail().contains("threshold"));
    }

    @Test
    void classifyForQuarantineShouldBackfillMissingDqScoreForValidTrade() {
        TradeEvent event = validTradeEvent()
                .dqScore(null)
                .build();

        DqRejectedTradeEvent rejected = DwdEtlJob.classifyForQuarantine(event);

        assertNull(rejected);
        assertEquals(new BigDecimal("1.0000"), event.getDqScore());
    }

    @Test
    void classifyForQuarantineShouldRejectInvalidPrice() {
        TradeEvent event = validTradeEvent()
                .price(BigDecimal.ZERO)
                .dqScore(new BigDecimal("0.88"))
                .build();

        DqRejectedTradeEvent rejected = DwdEtlJob.classifyForQuarantine(event);

        assertNotNull(rejected);
        assertEquals("INVALID_PRICE", rejected.getReasonCode());
        assertEquals("price is null or <= 0", rejected.getReasonDetail());
    }

    private TradeEvent.TradeEventBuilder validTradeEvent() {
        return TradeEvent.builder()
                .symbol("BTC-USDT")
                .sourceExchange("OKX")
                .sourceSymbol("BTC-USDT")
                .tradeId(1001L)
                .eventTime(1710000000000L)
                .tradeTime(1710000000000L)
                .price(new BigDecimal("65000.12"))
                .quantity(new BigDecimal("0.0500"))
                .isBuyerMaker(Boolean.FALSE)
                .latencyMs(120L);
    }
}
