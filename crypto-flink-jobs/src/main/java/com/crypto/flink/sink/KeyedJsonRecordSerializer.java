package com.crypto.flink.sink;

import com.crypto.common.entity.AlertRecord;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.JsonUtil;
import org.apache.flink.connector.kafka.sink.KafkaRecordSerializationSchema;
import org.apache.flink.util.function.SerializableFunction;
import org.apache.kafka.clients.producer.ProducerRecord;

import java.nio.charset.StandardCharsets;

/**
 * 带 key 的 JSON 写入（C-06）：同一 key 始终进同一分区，分区内有序，同一交易对的修正版不会被旧版超车。
 * K 线以「交易对|周期」为 key，告警以交易对为 key。
 */
public final class KeyedJsonRecordSerializer<T> implements KafkaRecordSerializationSchema<T> {

    private static final long serialVersionUID = 1L;

    private final String topic;
    private final SerializableFunction<T, String> key;

    private KeyedJsonRecordSerializer(String topic, SerializableFunction<T, String> key) {
        this.topic = topic;
        this.key = key;
    }

    public static KeyedJsonRecordSerializer<KlineData> klines(String topic) {
        return new KeyedJsonRecordSerializer<>(topic, kline -> kline.getSymbol() + "|" + kline.getInterval());
    }

    public static KeyedJsonRecordSerializer<AlertRecord> alerts(String topic) {
        return new KeyedJsonRecordSerializer<>(topic, AlertRecord::getSymbol);
    }

    @Override
    public ProducerRecord<byte[], byte[]> serialize(T element, KafkaSinkContext context, Long timestamp) {
        String recordKey = key.apply(element);
        return new ProducerRecord<>(topic,
                recordKey == null ? null : recordKey.getBytes(StandardCharsets.UTF_8),
                JsonUtil.toJson(element).getBytes(StandardCharsets.UTF_8));
    }
}
