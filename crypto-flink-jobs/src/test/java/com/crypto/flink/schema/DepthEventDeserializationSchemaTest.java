package com.crypto.flink.schema;

import com.crypto.common.entity.DepthEvent;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class DepthEventDeserializationSchemaTest {

    private final DepthEventDeserializationSchema schema = new DepthEventDeserializationSchema();

    @Test
    void 合法消息应反序列化() throws Exception {
        String json = """
                {"symbol":"BTC-USDT","exchange":"binance","eventTime":1700000000000,
                 "bids":[{"price":99,"quantity":2}],"asks":[{"price":101,"quantity":1}]}
                """;

        DepthEvent event = schema.deserialize(json.getBytes(StandardCharsets.UTF_8));

        assertEquals("BTC-USDT", event.getSymbol());
        assertEquals("binance", event.getExchange());
    }

    @Test
    void 非Json和畸形Json应被隔离() throws Exception {
        assertNull(schema.deserialize("not-json".getBytes(StandardCharsets.UTF_8)));
        assertNull(schema.deserialize("{bad-json".getBytes(StandardCharsets.UTF_8)));
    }
}
