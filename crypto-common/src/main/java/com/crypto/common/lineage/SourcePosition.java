package com.crypto.common.lineage;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/** 消费端 Kafka 位置由解码器附加，不接受业务 JSON 提供的位置。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SourcePosition implements Serializable {

    private static final long serialVersionUID = 1L;

    private String topic;
    private int partition;
    private long offset;
    private String keyBase64;

    public SourcePosition copy() {
        return new SourcePosition(topic, partition, offset, keyBase64);
    }
}
