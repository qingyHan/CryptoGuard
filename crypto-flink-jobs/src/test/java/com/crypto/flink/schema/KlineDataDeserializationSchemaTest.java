package com.crypto.flink.schema;

import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

class KlineDataDeserializationSchemaTest {

    private final KlineDataDeserializationSchema schema = new KlineDataDeserializationSchema();

    @Test
    void deserializeValidJsonShouldReturnKline() throws Exception {
        KlineData kline = KlineData.builder()
                .symbol("BTC-USDT")
                .interval("1m")
                .openTime(LocalDateTime.of(2026, 4, 16, 10, 0))
                .closeTime(LocalDateTime.of(2026, 4, 16, 10, 0, 59))
                .open(new BigDecimal("100.00"))
                .high(new BigDecimal("101.00"))
                .low(new BigDecimal("99.00"))
                .close(new BigDecimal("100.50"))
                .volume(new BigDecimal("12.34"))
                .quoteVolume(new BigDecimal("1234.00"))
                .trades(42)
                .build();

        KlineData decoded = schema.deserialize(JsonUtil.toJson(kline).getBytes(StandardCharsets.UTF_8));

        assertEquals("BTC-USDT", decoded.getSymbol());
        assertEquals("1m", decoded.getInterval());
        assertEquals(new BigDecimal("100.50"), decoded.getClose());
        assertEquals(LocalDateTime.of(2026, 4, 16, 10, 0), decoded.getOpenTime());
    }

    @Test
    void deserializeNonJsonShouldReturnNull() throws Exception {
        assertNull(schema.deserialize("not-json".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void deserializeMalformedJsonShouldReturnNull() throws Exception {
        assertNull(schema.deserialize("{invalid-json".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void deserializeNullEmptyAndWhitespaceShouldReturnNull() throws Exception {
        assertNull(schema.deserialize(null));
        assertNull(schema.deserialize(new byte[0]));
        assertNull(schema.deserialize("  \n\t ".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void deserializeOversizedMalformedJsonShouldReturnNull() throws Exception {
        assertNull(schema.deserialize(("{" + "x".repeat(256)).getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void exposesStableFlinkSchemaContract() {
        assertFalse(schema.isEndOfStream(null));
        assertEquals(KlineData.class, schema.getProducedType().getTypeClass());
    }
}
