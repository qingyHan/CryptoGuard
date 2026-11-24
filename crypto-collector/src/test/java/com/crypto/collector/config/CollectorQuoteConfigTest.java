package com.crypto.collector.config;

import com.crypto.common.market.MarketQuotePolicy;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;
import java.math.BigDecimal;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class CollectorQuoteConfigTest {
    @Test
    void environmentSettingsReachQuoteEligibilityThroughApplicationBindings() {
        var yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new PropertiesPropertySource("collector-yaml", yaml.getObject()));
            context.getEnvironment().getPropertySources().addFirst(new SystemEnvironmentPropertySource(
                    "synthetic-quote-settings", Map.of("MARKET_QUOTE_MAX_AGE_MS", "1234",
                    "MARKET_QUOTE_MAX_FUTURE_SKEW_MS", "99")));
            context.register(CollectorQuoteConfig.class);
            context.refresh();
            var policy = context.getBean(MarketQuotePolicy.class);
            assertEquals(1234, policy.maxAgeMs());
            assertEquals(99, policy.maxFutureSkewMs());
            assertTrue(policy.assess(1_000L, BigDecimal.ONE, BigDecimal.ONE, 2_233L).current());
            assertEquals(MarketQuotePolicy.Status.STALE, policy.assess(1_000L, BigDecimal.ONE, BigDecimal.ONE, 2_234L).status());
        }
    }
}
