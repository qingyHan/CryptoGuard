package com.crypto.common.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/** Kafka 消息无法按声明 schema 解码时保存的原始证据。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class KafkaDecodeFailure implements Serializable {

    private static final long serialVersionUID = 1L;
    public static final String SCHEMA_ID = "kafka-decode-failure";

    private String schemaVersion;
    private String expectedPayloadSchema;
    private String topic;
    private int partition;
    private long offset;
    private Long recordTimestamp;
    private String keyBase64;
    private String payloadBase64;
    private String failureType;
    private String failureMessage;
    private long observedAtEpochMs;
}
