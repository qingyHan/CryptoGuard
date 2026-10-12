package com.crypto.flink.schema;

import com.crypto.common.entity.KafkaDecodeFailure;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/** 解码成功的领域事件或携带原始 Kafka 元数据的失败证据。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DecodedKafkaRecord<T> implements Serializable {

    private static final long serialVersionUID = 1L;

    private T event;
    private KafkaDecodeFailure failure;

    public static <T> DecodedKafkaRecord<T> success(T event) {
        return new DecodedKafkaRecord<>(event, null);
    }

    public static <T> DecodedKafkaRecord<T> failure(KafkaDecodeFailure failure) {
        return new DecodedKafkaRecord<>(null, failure);
    }

    public boolean isSuccess() {
        return event != null && failure == null;
    }
}
