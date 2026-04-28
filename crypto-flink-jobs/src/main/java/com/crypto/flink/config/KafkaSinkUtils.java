package com.crypto.flink.config;

import org.apache.flink.connector.base.DeliveryGuarantee;
import org.apache.flink.connector.kafka.sink.KafkaSinkBuilder;
import org.apache.kafka.clients.producer.ProducerConfig;

/**
 * Shared Kafka sink defaults for local and production Flink jobs.
 */
public final class KafkaSinkUtils {

    public static final String DEFAULT_TRANSACTION_TIMEOUT_MS = "300000";

    private KafkaSinkUtils() {
    }

    public static <T> KafkaSinkBuilder<T> withExactlyOnce(KafkaSinkBuilder<T> builder, String transactionalIdPrefix) {
        return builder
                .setDeliveryGuarantee(DeliveryGuarantee.EXACTLY_ONCE)
                .setTransactionalIdPrefix(transactionalIdPrefix)
                .setProperty(ProducerConfig.TRANSACTION_TIMEOUT_CONFIG, DEFAULT_TRANSACTION_TIMEOUT_MS);
    }
}
