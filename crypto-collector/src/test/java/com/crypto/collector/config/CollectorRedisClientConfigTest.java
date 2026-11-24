package com.crypto.collector.config;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.resource.ClientResources;
import io.lettuce.core.resource.DefaultClientResources;
import io.lettuce.core.resource.Delay;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class CollectorRedisClientConfigTest {

    private final CollectorRedisClientConfig config = new CollectorRedisClientConfig();

    @Test
    void disconnectedCommandsFailFastInsteadOfQueueingUntilTimeout() {
        LettuceClientConfiguration.LettuceClientConfigurationBuilder builder = LettuceClientConfiguration.builder();
        config.collectorRedisFailFast().customize(builder);

        ClientOptions options = builder.build().getClientOptions().orElseThrow();
        assertThat(options.getDisconnectedBehavior()).isEqualTo(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS);
        assertThat(options.isAutoReconnect()).isTrue();
    }

    @Test
    void reconnectBackoffIsCappedAtTwoSeconds() {
        DefaultClientResources.Builder builder = DefaultClientResources.builder();
        config.collectorRedisReconnectDelay().customize(builder);
        ClientResources resources = builder.build();
        try {
            Delay delay = resources.reconnectDelay();
            assertThat(delay.createDelay(1)).isLessThanOrEqualTo(Duration.ofSeconds(2));
            assertThat(delay.createDelay(30)).isEqualTo(Duration.ofSeconds(2));
        } finally {
            resources.shutdown();
        }
    }
}
