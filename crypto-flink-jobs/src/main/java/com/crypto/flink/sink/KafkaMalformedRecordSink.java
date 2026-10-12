package com.crypto.flink.sink;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.utils.JsonUtil;
import com.crypto.flink.config.KafkaSinkUtils;
import com.crypto.flink.schema.DecodedKafkaRecord;
import org.apache.flink.api.common.serialization.SimpleStringSchema;
import org.apache.flink.api.common.typeinfo.Types;
import org.apache.flink.connector.kafka.sink.KafkaRecordSerializationSchema;
import org.apache.flink.connector.kafka.sink.KafkaSink;
import org.apache.flink.streaming.api.datastream.DataStream;

/** 将 schema 解码失败证据写入统一、不可自动重放的 Kafka topic。 */
public final class KafkaMalformedRecordSink {

    private KafkaMalformedRecordSink() {
    }

    public static <T> void attach(DataStream<DecodedKafkaRecord<T>> decoded,
            String bootstrapServers, String transactionalIdPrefix, String operatorName) {
        KafkaSink<String> sink = KafkaSinkUtils.withExactlyOnce(
                KafkaSink.<String>builder().setBootstrapServers(bootstrapServers)
                        .setRecordSerializer(KafkaRecordSerializationSchema.builder()
                                .setTopic(KafkaTopics.CRYPTO_INGEST_MALFORMED)
                                .setValueSerializationSchema(new SimpleStringSchema())
                                .build()),
                transactionalIdPrefix).build();

        decoded.filter(record -> record != null && record.getFailure() != null)
                .map(record -> JsonUtil.toJson(record.getFailure()))
                .returns(Types.STRING)
                .sinkTo(sink)
                .name(operatorName);
    }
}
