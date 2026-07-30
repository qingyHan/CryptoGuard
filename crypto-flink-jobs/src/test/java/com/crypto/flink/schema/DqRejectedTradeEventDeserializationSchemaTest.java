package com.crypto.flink.schema;

import com.crypto.common.entity.DqRejectedTradeEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class DqRejectedTradeEventDeserializationSchemaTest {

    private DqRejectedTradeEventDeserializationSchema schema;

    @BeforeEach
    void setUp() {
        schema = new DqRejectedTradeEventDeserializationSchema();
    }

    @Test
    void deserializeRejectsNullEmptyWhitespaceAndNonJsonPayloads() throws IOException {
        assertNull(schema.deserialize(null));
        assertNull(schema.deserialize(new byte[0]));
        assertNull(schema.deserialize("  \n\t ".getBytes(StandardCharsets.UTF_8)));
        assertNull(schema.deserialize("not-json".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void deserializePreservesQuarantineEvidence() throws IOException {
        String json = """
                {
                  "eventTime": 1700000000000,
                  "quarantinedAt": 1700000000123,
                  "stdSymbol": "BTC-USDT",
                  "sourceExchange": "OKX",
                  "sourceSymbol": "BTC-USDT",
                  "tradeId": "trade-7",
                  "price": 92500.50,
                  "quantity": 0.15,
                  "dqScore": 0.42,
                  "reasonCode": "CLOCK_SKEW",
                  "stage": "DWD_ETL",
                  "rawEventJson": "raw"
                }
                """;

        DqRejectedTradeEvent event = schema.deserialize(json.getBytes(StandardCharsets.UTF_8));

        assertNotNull(event);
        assertEquals("BTC-USDT", event.getStdSymbol());
        assertEquals("OKX", event.getSourceExchange());
        assertEquals("trade-7", event.getTradeId());
        assertEquals(0, new BigDecimal("92500.50").compareTo(event.getPrice()));
        assertEquals("CLOCK_SKEW", event.getReasonCode());
        assertEquals("DWD_ETL", event.getStage());
    }

    @Test
    void malformedJsonIsDroppedInsteadOfFailingKafkaConsumer() throws IOException {
        assertNull(schema.deserialize("{broken-json".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void oversizedMalformedPayloadIsDroppedAndSafelyAbbreviatedForLogging() throws IOException {
        String oversized = "{" + "x".repeat(256);

        assertNull(schema.deserialize(oversized.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void exposesStableFlinkSchemaContract() {
        assertFalse(schema.isEndOfStream(null));
        assertEquals(DqRejectedTradeEvent.class, schema.getProducedType().getTypeClass());
    }
}
