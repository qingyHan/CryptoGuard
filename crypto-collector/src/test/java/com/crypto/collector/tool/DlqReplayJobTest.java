package com.crypto.collector.tool;

import com.crypto.common.entity.TradeDlqEnvelope;
import com.crypto.common.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;

class DlqReplayJobTest {

    @Test
    void rejectsMalformedEnvelope() {
        assertThrows(IllegalArgumentException.class,
                () -> DlqReplayJob.parseAndValidate("{}", "crypto-trades"));
    }

    @Test
    void validatesCanonicalEnvelope() {
        TradeDlqEnvelope envelope = TradeDlqEnvelope.builder()
                .schemaVersion(TradeDlqEnvelope.SCHEMA_ID)
                .originalTopic("crypto-trades")
                .originalKey("BTC-USDT")
                .payload("{\"id\":\"event-1\"}")
                .replayAttempts(0)
                .build();
        TradeDlqEnvelope parsed = DlqReplayJob.parseAndValidate(JsonUtil.toJson(envelope), "crypto-trades");
        assertEquals("BTC-USDT", parsed.getOriginalKey());
    }
}
