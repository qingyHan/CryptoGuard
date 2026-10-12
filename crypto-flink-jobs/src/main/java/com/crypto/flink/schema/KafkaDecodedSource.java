package com.crypto.flink.schema;

import com.crypto.flink.sink.KafkaMalformedRecordSink;
import org.apache.flink.api.common.eventtime.TimestampAssigner;
import org.apache.flink.api.common.eventtime.TimestampAssignerSupplier;
import org.apache.flink.api.common.eventtime.WatermarkGenerator;
import org.apache.flink.api.common.eventtime.WatermarkGeneratorSupplier;
import org.apache.flink.api.common.eventtime.WatermarkOutput;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;

/** Kafka 解码边界：失败证据进入隔离主题，成功事件保留原有分区水位和空闲检测语义。 */
public final class KafkaDecodedSource {
    private KafkaDecodedSource() {
    }

    public static <T> DataStream<T> read(StreamExecutionEnvironment env,
            KafkaSource<DecodedKafkaRecord<T>> source, WatermarkStrategy<T> watermarks,
            String name, String bootstrapServers, String transactionPrefix, Class<T> payloadType) {
        DataStream<DecodedKafkaRecord<T>> decoded = env.fromSource(source,
                new DecodedWatermarks<>(watermarks), name);
        KafkaMalformedRecordSink.attach(decoded, bootstrapServers, transactionPrefix, name + " Malformed");
        return decoded.filter(DecodedKafkaRecord::isSuccess)
                .map(DecodedKafkaRecord::getEvent).returns(payloadType);
    }

    /** 在 Kafka 分区内推进水位；坏消息不能伪造事件时间或刷新业务流的空闲状态。 */
    static final class DecodedWatermarks<T> implements WatermarkStrategy<DecodedKafkaRecord<T>> {
        private static final long serialVersionUID = 1L;
        private final WatermarkStrategy<T> delegate;

        DecodedWatermarks(WatermarkStrategy<T> delegate) {
            this.delegate = delegate;
        }

        @Override
        public TimestampAssigner<DecodedKafkaRecord<T>> createTimestampAssigner(
                TimestampAssignerSupplier.Context context) {
            TimestampAssigner<T> assigner = delegate.createTimestampAssigner(context);
            return (record, timestamp) -> record.isSuccess()
                    ? assigner.extractTimestamp(record.getEvent(), timestamp) : Long.MIN_VALUE;
        }

        @Override
        public WatermarkGenerator<DecodedKafkaRecord<T>> createWatermarkGenerator(
                WatermarkGeneratorSupplier.Context context) {
            WatermarkGenerator<T> generator = delegate.createWatermarkGenerator(context);
            return new WatermarkGenerator<>() {
                @Override
                public void onEvent(DecodedKafkaRecord<T> record, long timestamp, WatermarkOutput output) {
                    if (record.isSuccess()) {
                        generator.onEvent(record.getEvent(), timestamp, output);
                    }
                }

                @Override
                public void onPeriodicEmit(WatermarkOutput output) {
                    generator.onPeriodicEmit(output);
                }
            };
        }
    }
}
