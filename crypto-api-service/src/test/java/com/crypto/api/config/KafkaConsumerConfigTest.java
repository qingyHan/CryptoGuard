package com.crypto.api.config;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.listener.ContainerProperties;

import static org.assertj.core.api.Assertions.assertThat;

class KafkaConsumerConfigTest {

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void configuresListenerStartupAcknowledgmentAndTransactionIsolation(boolean autoStartup) {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withUserConfiguration(KafkaConsumerConfig.class);
        // true 分支不传属性，验证默认行为仍为自动消费。
        if (!autoStartup) {
            runner = runner.withPropertyValues("spring.kafka.listener.auto-startup=false");
        }
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            ConsumerFactory<?, ?> consumerFactory = context.getBean(ConsumerFactory.class);
            assertThat(consumerFactory.getConfigurationProperties())
                    .containsEntry(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed");
            var factory = context.getBean("kafkaListenerContainerFactory",
                    ConcurrentKafkaListenerContainerFactory.class);
            var container = factory.createContainer("startup-contract-test");
            assertThat(container.isAutoStartup()).isEqualTo(autoStartup);
            assertThat(container.getContainerProperties().getAckMode())
                    .isEqualTo(ContainerProperties.AckMode.MANUAL_IMMEDIATE);
        });
    }
}
