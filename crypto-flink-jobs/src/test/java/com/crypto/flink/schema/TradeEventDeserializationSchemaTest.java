package com.crypto.flink.schema;

import com.crypto.common.entity.TradeEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class TradeEventDeserializationSchemaTest {

    private TradeEventDeserializationSchema schema;

    @BeforeEach
    void setUp() {
        schema = new TradeEventDeserializationSchema();
    }

    @Test
    void deserialize_null_returnsNull() throws IOException {
        assertNull(schema.deserialize(null));
    }

    @Test
    void deserialize_emptyArray_returnsNull() throws IOException {
        assertNull(schema.deserialize(new byte[0]));
    }

    @Test
    void deserialize_whitespaceOnly_returnsNull() throws IOException {
        assertNull(schema.deserialize("   \n\t  ".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void deserialize_nonJsonPayload_returnsNull() throws IOException {
        assertNull(schema.deserialize("not-json-data".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void deserialize_validTradeJson_returnsTradeEvent() throws IOException {
        String json = """
                {
                    "e": "trade",
                    "E": 1700000000000,
                    "s": "BTC_USDT",
                    "t": 12345,
                    "p": "92500.50",
                    "q": "0.15",
                    "T": 1700000000000,
                    "m": true
                }
                """;

        TradeEvent event = schema.deserialize(json.getBytes(StandardCharsets.UTF_8));

        assertNotNull(event);
        assertEquals("trade", event.getEventType());
        assertEquals("BTC_USDT", event.getSymbol());
        assertEquals(0, new BigDecimal("92500.50").compareTo(event.getPrice()));
        assertEquals(0, new BigDecimal("0.15").compareTo(event.getQuantity()));
        assertEquals(12345L, event.getTradeId());
        assertTrue(event.getIsBuyerMaker());
    }

    @Test
    void deserialize_malformedJson_returnsNull() throws IOException {
        String broken = "{\"e\":\"trade\", invalid json...}";
        assertNull(schema.deserialize(broken.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void deserialize_incompleteJson_returnsTradeEventWithNulls() throws IOException {
        // Valid JSON but missing fields — should still deserialize (nulls for missing fields)
        String partial = "{\"e\":\"trade\",\"s\":\"ETH_USDT\"}";
        TradeEvent event = schema.deserialize(partial.getBytes(StandardCharsets.UTF_8));
        assertNotNull(event);
        assertEquals("ETH_USDT", event.getSymbol());
        assertNull(event.getPrice());
    }

    @Test
    void isEndOfStream_returnsFalse() {
        assertFalse(schema.isEndOfStream(new TradeEvent()));
        assertFalse(schema.isEndOfStream(null));
    }

    @Test
    void getProducedType_returnsTradeEventType() {
        assertNotNull(schema.getProducedType());
        assertEquals(TradeEvent.class, schema.getProducedType().getTypeClass());
    }
}
