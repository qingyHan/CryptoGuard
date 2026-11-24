package com.crypto.common.entity;

import com.crypto.common.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class TradeEventContractTest {

    @Test
    void canonicalMetadataShouldLiveOnTheOnlyTradeEventContract() {
        TradeEvent event = event(42L, "101.250", "0.50");

        event.ensureCanonicalMetadata();
        Long firstIngestTime = event.getIngestTime();
        String firstEventId = event.getEventId();
        event.ensureCanonicalMetadata();

        assertEquals(TradeEvent.SCHEMA_ID, event.getSchemaVersion());
        assertEquals(firstEventId, event.getEventId());
        assertEquals(firstIngestTime, event.getIngestTime());
        assertEquals("BUY", event.getSide());
        assertEquals(0, new BigDecimal("50.625").compareTo(event.getQuoteQuantity()));
        assertEquals("event:" + firstEventId, event.getRawRef());

        event.setPrice(new BigDecimal("102.00"));
        event.ensureCanonicalMetadata();
        assertEquals(firstEventId, event.getEventId());
        assertEquals(0, new BigDecimal("51.000").compareTo(event.getQuoteQuantity()));
        assertEquals("event:" + firstEventId, event.getRawRef());

        TradeEvent restored = JsonUtil.fromJsonOrThrow(JsonUtil.toJson(event), TradeEvent.class);
        assertEquals(firstEventId, restored.getEventId());
        assertEquals(TradeEvent.SCHEMA_ID, restored.getSchemaVersion());
        assertNotNull(restored.getIngestTime());
    }

    @Test
    void sourceTradeIdShouldRemainStableAcrossCorrections() {
        TradeEvent original = event(42L, "101.25", "0.5");
        TradeEvent corrected = event(42L, "102.00", "0.5");

        assertEquals(TradeEvent.stableEventId(original), TradeEvent.stableEventId(corrected));
    }

    @Test
    void fallbackIdentityShouldIgnoreDecimalScaleButDetectDifferentTrades() {
        TradeEvent first = event(null, "101.250", "0.50");
        TradeEvent sameValue = event(null, "101.25", "0.5");
        TradeEvent differentPrice = event(null, "101.26", "0.5");

        assertEquals(TradeEvent.stableEventId(first), TradeEvent.stableEventId(sameValue));
        assertNotEquals(TradeEvent.stableEventId(first), TradeEvent.stableEventId(differentPrice));
    }

    @Test
    void fallbackIdentityShouldUseOrderIdsWhenExchangeOmitsTradeId() {
        TradeEvent first = event(null, "101.25", "0.5");
        first.setBuyerOrderId(1001L);
        TradeEvent second = event(null, "101.25", "0.5");
        second.setBuyerOrderId(1002L);

        assertNotEquals(TradeEvent.stableEventId(first), TradeEvent.stableEventId(second));
    }

    @Test
    void identityNormalizationPreservesCollectorIdsAndAlreadyPublishedIds() {
        TradeEvent canonical = event(42L, "101.25", "0.5");
        TradeEvent alternateCase = event(42L, "101.25", "0.5");
        alternateCase.setSourceExchange(" BINANCE ");

        assertEquals("74e0552b-c137-3981-8bc0-ece4d7b57638", canonical.resolvedEventId());
        assertEquals(canonical.resolvedEventId(), alternateCase.resolvedEventId());

        alternateCase.setEventId("published-historical-id");
        assertEquals("published-historical-id", alternateCase.resolvedEventId());
        assertEquals("published-historical-id", alternateCase.getEventId());

        canonical.setTradeId(null);
        alternateCase.setTradeId(null);
        alternateCase.setEventId(null);
        alternateCase.setSymbol(" btc-usdt ");
        assertEquals(canonical.resolvedEventId(), alternateCase.resolvedEventId());
    }

    @Test
    void validityContractShouldRejectBlankSymbolNegativeLatencyAndOutOfRangeScore() {
        TradeEvent blankSymbol = event(42L, "101.25", "0.5");
        blankSymbol.setSymbol("   ");
        assertFalse(blankSymbol.isValid());

        TradeEvent negativeLatency = event(42L, "101.25", "0.5");
        negativeLatency.setLatencyMs(-1L);
        assertFalse(negativeLatency.isValid());

        TradeEvent invalidScore = event(42L, "101.25", "0.5");
        invalidScore.setDqScore(new BigDecimal("1.01"));
        assertFalse(invalidScore.isValid());
    }

    private static TradeEvent event(Long tradeId, String price, String quantity) {
        return TradeEvent.builder()
                .eventType("trade")
                .sourceExchange("binance")
                .sourceSymbol("BTCUSDT")
                .symbol("BTC-USDT")
                .eventTime(1_766_000_000_000L)
                .tradeTime(1_766_000_000_000L)
                .tradeId(tradeId)
                .price(new BigDecimal(price))
                .quantity(new BigDecimal(quantity))
                .isBuyerMaker(false)
                .latencyMs(12L)
                .dqScore(new BigDecimal("0.99"))
                .build();
    }
}
