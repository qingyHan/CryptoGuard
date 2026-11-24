package com.crypto.collector.config;

import com.crypto.common.market.MarketQuotePolicy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class CollectorQuoteConfig {
    @Bean
    public MarketQuotePolicy marketQuotePolicy(
            @Value("${collector.quote.max-age-ms}") long maxAgeMs,
            @Value("${collector.quote.max-future-skew-ms}") long maxFutureSkewMs) {
        return new MarketQuotePolicy(maxAgeMs, maxFutureSkewMs);
    }
}
