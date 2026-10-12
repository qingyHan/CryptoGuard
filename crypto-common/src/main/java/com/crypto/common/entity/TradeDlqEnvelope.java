package com.crypto.common.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/** 交易出口失败时写入 Kafka DLQ 的可重放信封。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TradeDlqEnvelope implements Serializable {

    private static final long serialVersionUID = 1L;
    public static final String SCHEMA_ID = "trade-dlq-envelope";

    private String schemaVersion;
    private String originalTopic;
    private String originalKey;
    private String eventId;
    private String payload;
    private String failureType;
    private String failureMessage;
    private long failedAtEpochMs;
    private int replayAttempts;

    public boolean isReplayable(String expectedTopic) {
        return SCHEMA_ID.equals(schemaVersion)
                && expectedTopic != null && expectedTopic.equals(originalTopic)
                && originalKey != null && !originalKey.isBlank()
                && payload != null && !payload.isBlank()
                && replayAttempts >= 0;
    }
}
