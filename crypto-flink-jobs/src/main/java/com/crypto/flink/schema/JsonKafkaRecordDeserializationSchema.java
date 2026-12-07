package com.crypto.flink.schema;

import com.crypto.common.entity.KafkaDecodeFailure;
import com.crypto.common.entity.KlineData;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.lineage.CanonicalKlineContract;
import com.crypto.common.lineage.SourcePosition;
import com.crypto.common.utils.JsonUtil;
import org.apache.flink.api.common.typeinfo.TypeInformation;
import org.apache.flink.connector.kafka.source.reader.deserializer.KafkaRecordDeserializationSchema;
import org.apache.flink.util.Collector;
import org.apache.kafka.clients.consumer.ConsumerRecord;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * JSON Kafka 解码边界。失败记录不会返回 null，而是保留 Kafka 定位信息和原始 bytes，
 * 由作业写入统一 malformed topic，避免 poison payload 静默蒸发。
 */
public final class JsonKafkaRecordDeserializationSchema<T>
        implements KafkaRecordDeserializationSchema<DecodedKafkaRecord<T>> {

    private static final long serialVersionUID = 1L;
    private static final int MAX_FAILURE_MESSAGE = 256;

    private final Class<T> payloadType;
    private final String payloadSchema;
    private final boolean canonicalKlines;

    public JsonKafkaRecordDeserializationSchema(Class<T> payloadType, String payloadSchema) {
        this(payloadType, payloadSchema, false);
    }

    private JsonKafkaRecordDeserializationSchema(Class<T> payloadType, String payloadSchema,
            boolean canonicalKlines) {
        this.payloadType = payloadType;
        this.payloadSchema = payloadSchema;
        this.canonicalKlines = canonicalKlines;
    }

    public static JsonKafkaRecordDeserializationSchema<KlineData> canonicalKlines() {
        return new JsonKafkaRecordDeserializationSchema<>(KlineData.class, KlineData.SCHEMA_ID, true);
    }

    @Override
    public void deserialize(ConsumerRecord<byte[], byte[]> record,
            Collector<DecodedKafkaRecord<T>> out) throws IOException {
        byte[] payload = record.value();
        T event;
        try {
            if (payload == null || payload.length == 0) {
                throw new IllegalArgumentException("payload is empty");
            }
            String json = new String(payload, StandardCharsets.UTF_8).trim();
            if (json.isEmpty() || json.charAt(0) != '{') {
                throw new IllegalArgumentException("payload is not a JSON object");
            }
            event = JsonUtil.fromJsonOrThrow(json, payloadType);
            if (event == null) {
                throw new IllegalArgumentException("decoder returned null");
            }
            if (event instanceof TradeEvent trade) {
                trade.setSourcePosition(new SourcePosition(record.topic(), record.partition(), record.offset(),
                        record.key() == null ? null : Base64.getEncoder().encodeToString(record.key())));
            }
            if (canonicalKlines) {
                CanonicalKlineContract.require((KlineData) event);
            }
        } catch (Exception failure) {
            String message = failure.getMessage() == null ? "" : failure.getMessage();
            if (message.length() > MAX_FAILURE_MESSAGE) {
                message = message.substring(0, MAX_FAILURE_MESSAGE);
            }
            out.collect(DecodedKafkaRecord.failure(KafkaDecodeFailure.builder()
                    .schemaVersion(KafkaDecodeFailure.SCHEMA_ID)
                    .expectedPayloadSchema(payloadSchema)
                    .topic(record.topic())
                    .partition(record.partition())
                    .offset(record.offset())
                    .recordTimestamp(record.timestamp() < 0 ? null : record.timestamp())
                    .keyBase64(record.key() == null ? null : Base64.getEncoder().encodeToString(record.key()))
                    .payloadBase64(payload == null ? null : Base64.getEncoder().encodeToString(payload))
                    .failureType(failure.getClass().getSimpleName())
                    .failureMessage(message)
                    .observedAtEpochMs(System.currentTimeMillis())
                    .build()));
            return;
        }
        // 下游故障必须触发作业恢复，不能被误分类为输入格式错误。
        out.collect(DecodedKafkaRecord.success(event));
    }

    @Override
    @SuppressWarnings({"rawtypes", "unchecked"})
    public TypeInformation<DecodedKafkaRecord<T>> getProducedType() {
        return (TypeInformation) TypeInformation.of(DecodedKafkaRecord.class);
    }
}
