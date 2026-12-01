package com.crypto.flink.schema;

import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.JsonUtil;
import org.apache.flink.util.Collector;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertFalse;

class JsonKafkaRecordDeserializationSchemaTest {

    @Test
    void consumerCoordinatesOverrideForgedPayloadMetadataAndNeverReturnToJson() throws Exception {
        String json = "{\"s\":\"BTC-USDT\",\"sourcePosition\":{\"topic\":\"forged\",\"offset\":999}}";
        List<DecodedKafkaRecord<TradeEvent>> output = new ArrayList<>();
        byte[] key = "BTC-USDT".getBytes(StandardCharsets.UTF_8);
        new JsonKafkaRecordDeserializationSchema<>(TradeEvent.class, TradeEvent.SCHEMA_ID).deserialize(
                new ConsumerRecord<>("dwd-trades", 2, 42L, key, json.getBytes(StandardCharsets.UTF_8)), collector(output));
        var event = output.getFirst().getEvent();
        assertEquals("dwd-trades", event.getSourcePosition().getTopic());
        assertEquals(2, event.getSourcePosition().getPartition());
        assertEquals(42L, event.getSourcePosition().getOffset());
        assertEquals(Base64.getEncoder().encodeToString(key), event.getSourcePosition().getKeyBase64());
        assertFalse(JsonUtil.toJson(event).contains("sourcePosition"));
    }

    @Test
    void canonicalCandleDecoderQuarantinesMissingRevisionAndAcceptsTheNextCompleteFact() throws Exception {
        var bar = com.crypto.common.entity.KlineData.builder().symbol("BTC-USDT").interval("1m")
                .openTime(java.time.LocalDateTime.of(2026, 12, 1, 10, 0))
                .closeTime(java.time.LocalDateTime.of(2026, 12, 1, 10, 1))
                .open(BigDecimal.TEN).high(BigDecimal.TEN).low(BigDecimal.TEN).close(BigDecimal.TEN)
                .volume(BigDecimal.ONE).quoteVolume(BigDecimal.TEN).trades(1).build();
        var schema = JsonKafkaRecordDeserializationSchema.canonicalKlines();
        List<DecodedKafkaRecord<com.crypto.common.entity.KlineData>> output = new ArrayList<>();
        schema.deserialize(new ConsumerRecord<>("klines", 0, 0, null,
                JsonUtil.toJson(bar).getBytes(StandardCharsets.UTF_8)), collector(output));
        bar.setSourceVersion(9_007_199_254_740_993L);
        schema.deserialize(new ConsumerRecord<>("klines", 0, 1, null,
                JsonUtil.toJson(bar).getBytes(StandardCharsets.UTF_8)), collector(output));
        assertFalse(output.getFirst().isSuccess());
        assertEquals(com.crypto.common.entity.KlineData.SCHEMA_ID,
                output.getFirst().getFailure().getExpectedPayloadSchema());
        assertEquals(bar.getSourceVersion(), output.getLast().getEvent().getSourceVersion());
    }

    @Test
    void downstreamFailureMustPropagateInsteadOfBecomingMalformedInput() {
        var schema = new JsonKafkaRecordDeserializationSchema<>(TradeEvent.class, TradeEvent.SCHEMA_ID);
        var failure = new IllegalStateException("下游存储不可用");
        Collector<DecodedKafkaRecord<TradeEvent>> downstream = new Collector<>() {
            @Override
            public void collect(DecodedKafkaRecord<TradeEvent> record) {
                throw failure;
            }

            @Override
            public void close() {
            }
        };
        assertSame(failure, assertThrows(IllegalStateException.class, () -> schema.deserialize(
                new ConsumerRecord<>("trades", 0, 1L, null, "{}".getBytes(StandardCharsets.UTF_8)), downstream)));
    }

    @Test
    void malformedRecordMustNotPreventTheNextValidRecordAcrossPayloadTypes() throws Exception {
        for (Class<?> type : List.of(TradeEvent.class, com.crypto.common.entity.KlineData.class,
                com.crypto.common.entity.DepthEvent.class, com.crypto.common.entity.DqRejectedTradeEvent.class)) {
            assertRecovery(type);
        }
    }

    private <T> void assertRecovery(Class<T> type) throws Exception {
        var schema = new JsonKafkaRecordDeserializationSchema<>(type, type.getSimpleName());
        List<DecodedKafkaRecord<T>> output = new ArrayList<>();
        for (String payload : java.util.Arrays.asList(null, "", "  \n\t ", "{broken", "[]", "null", "{}")) {
            schema.deserialize(new ConsumerRecord<>("events", 0, output.size(), null,
                    payload == null ? null : payload.getBytes(StandardCharsets.UTF_8)), collector(output));
        }
        assertEquals(7, output.size());
        assertTrue(output.subList(0, 6).stream().allMatch(record -> record.getFailure() != null));
        assertTrue(output.getLast().isSuccess());
    }

    @Test
    void sharedDecoderPreservesBusinessFieldsAndTimeAcrossSchemas() throws Exception {
        var trade = decode(TradeEvent.class, """
                {"s":"BTC-USDT","t":12345,"p":"92500.50","q":"0.15","m":true}
                """);
        assertEquals(12345L, trade.getTradeId());
        assertEquals(new BigDecimal("92500.50"), trade.getPrice());
        assertTrue(trade.getIsBuyerMaker());
        var kline = decode(com.crypto.common.entity.KlineData.class, """
                {"symbol":"BTC-USDT","interval":"1m","openTime":"2026-04-16 10:00:00","close":"100.50"}
                """);
        assertEquals(java.time.LocalDateTime.of(2026, 4, 16, 10, 0), kline.getOpenTime());
        assertEquals(new BigDecimal("100.50"), kline.getClose());
        var depth = decode(com.crypto.common.entity.DepthEvent.class, """
                {"symbol":"BTC-USDT","exchange":"binance","bids":[{"price":99,"quantity":2}]}
                """);
        assertEquals("binance", depth.getExchange());
        assertEquals(new BigDecimal("99"), depth.getBids().getFirst().getPrice());
        var rejected = decode(com.crypto.common.entity.DqRejectedTradeEvent.class, """
                {"stdSymbol":"BTC-USDT","sourceExchange":"okx","tradeId":"trade-7","reasonCode":"CLOCK_SKEW","rawEventJson":"raw"}
                """);
        assertEquals("trade-7", rejected.getTradeId());
        assertEquals("CLOCK_SKEW", rejected.getReasonCode());
        assertEquals("raw", rejected.getRawEventJson());
    }

    private <T> T decode(Class<T> type, String json) throws Exception {
        List<DecodedKafkaRecord<T>> output = new ArrayList<>();
        new JsonKafkaRecordDeserializationSchema<>(type, type.getSimpleName()).deserialize(
                new ConsumerRecord<>("events", 0, 1L, null, json.getBytes(StandardCharsets.UTF_8)), collector(output));
        assertTrue(output.getFirst().isSuccess(), () -> String.valueOf(output.getFirst().getFailure()));
        return output.getFirst().getEvent();
    }

    @Test
    void malformedPayloadShouldPreserveKafkaCoordinatesAndRawBytes() throws Exception {
        JsonKafkaRecordDeserializationSchema<TradeEvent> schema =
                new JsonKafkaRecordDeserializationSchema<>(TradeEvent.class, TradeEvent.SCHEMA_ID);
        byte[] raw = "not-json".getBytes(StandardCharsets.UTF_8);
        ConsumerRecord<byte[], byte[]> record = new ConsumerRecord<>(
                "crypto-trades", 3, 42L, "BTC-USDT".getBytes(StandardCharsets.UTF_8), raw);
        List<DecodedKafkaRecord<TradeEvent>> output = new ArrayList<>();

        schema.deserialize(record, collector(output));

        assertEquals(1, output.size());
        assertNotNull(output.getFirst().getFailure());
        assertEquals("crypto-trades", output.getFirst().getFailure().getTopic());
        assertEquals(3, output.getFirst().getFailure().getPartition());
        assertEquals(42L, output.getFirst().getFailure().getOffset());
        assertEquals(Base64.getEncoder().encodeToString(raw),
                output.getFirst().getFailure().getPayloadBase64());
    }

    @Test
    void validPayloadShouldEmitDomainEventWithoutFailure() throws Exception {
        TradeEvent event = TradeEvent.builder()
                .sourceExchange("okx")
                .sourceSymbol("BTC-USDT")
                .symbol("BTC-USDT")
                .price(new BigDecimal("100"))
                .quantity(BigDecimal.ONE)
                .eventTime(1_780_000_000_000L)
                .tradeTime(1_780_000_000_000L)
                .build();
        byte[] raw = JsonUtil.toJson(event).getBytes(StandardCharsets.UTF_8);
        ConsumerRecord<byte[], byte[]> record = new ConsumerRecord<>(
                "crypto-trades", 0, 1L, null, raw);
        List<DecodedKafkaRecord<TradeEvent>> output = new ArrayList<>();

        new JsonKafkaRecordDeserializationSchema<>(TradeEvent.class, TradeEvent.SCHEMA_ID)
                .deserialize(record, collector(output));

        assertEquals(1, output.size());
        assertTrue(output.getFirst().isSuccess());
        assertEquals("BTC-USDT", output.getFirst().getEvent().getSymbol());
    }

    private static <T> Collector<T> collector(List<T> output) {
        return new Collector<>() {
            @Override
            public void collect(T record) {
                output.add(record);
            }

            @Override
            public void close() {
                // 测试收集器不持有外部资源。
            }
        };
    }
}
