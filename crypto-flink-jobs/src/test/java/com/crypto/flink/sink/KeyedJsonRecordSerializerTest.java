package com.crypto.flink.sink;

import com.crypto.common.entity.KlineData;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * C-06：crypto-kline、crypto-alerts 写入不带 key，同一交易对的修正版可能落到不同分区，被旧版超车。
 * 带 key 后同一交易对（K 线还按周期）始终进同一分区，分区内有序。
 */
class KeyedJsonRecordSerializerTest {

    @Test
    void klinesAreKeyedBySymbolAndInterval() {
        KeyedJsonRecordSerializer<KlineData> serializer = KeyedJsonRecordSerializer.klines("crypto-kline");
        KlineData kline = KlineData.builder().symbol("BTC-USDT").interval("1m")
                .openTime(LocalDateTime.of(2026, 11, 4, 8, 0)).build();

        ProducerRecord<byte[], byte[]> record = serializer.serialize(kline, null, 1L);

        assertEquals("crypto-kline", record.topic());
        assertEquals("BTC-USDT|1m", new String(record.key(), StandardCharsets.UTF_8));
        assertTrue(new String(record.value(), StandardCharsets.UTF_8).contains("\"symbol\":\"BTC-USDT\""));
    }

    @Test
    void sameSymbolDifferentIntervalsAreDifferentKeys() {
        KeyedJsonRecordSerializer<KlineData> serializer = KeyedJsonRecordSerializer.klines("crypto-kline");
        KlineData fiveMinutes = KlineData.builder().symbol("BTC-USDT").interval("5m").build();

        assertEquals("BTC-USDT|5m",
                new String(serializer.serialize(fiveMinutes, null, 1L).key(), StandardCharsets.UTF_8));
    }
}
