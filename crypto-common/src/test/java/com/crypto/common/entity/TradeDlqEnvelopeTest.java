package com.crypto.common.entity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TradeDlqEnvelopeTest {

    @Test
    void onlyCanonicalEnvelopeForOriginalTopicIsReplayable() {
        TradeDlqEnvelope envelope = TradeDlqEnvelope.builder()
                .schemaVersion(TradeDlqEnvelope.SCHEMA_ID)
                .originalTopic("crypto-trades")
                .originalKey("BTC-USDT")
                .payload("{\"id\":\"event-1\"}")
                .replayAttempts(0)
                .build();

        assertTrue(envelope.isReplayable("crypto-trades"));
        assertFalse(envelope.isReplayable("other-topic"));
    }
}
