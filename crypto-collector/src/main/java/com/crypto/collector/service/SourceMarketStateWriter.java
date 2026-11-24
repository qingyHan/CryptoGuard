package com.crypto.collector.service;

import com.crypto.common.constants.RedisKeys;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.market.MarketQuotePolicy;
import com.crypto.common.market.QuoteAvailability;
import com.crypto.common.utils.JsonUtil;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 来源报价及兼容投影只有一个原子写入入口，传输心跳独立于报价资格。 */
@Component
public class SourceMarketStateWriter {
    private static final DefaultRedisScript<Long> UPDATE = new DefaultRedisScript<>();
    private static final long HEARTBEAT_TTL_MS = Duration.ofMinutes(5).toMillis();
    static {
        UPDATE.setLocation(new ClassPathResource("lua/update-source-quote.lua"));
        UPDATE.setResultType(Long.class);
    }

    private final StringRedisTemplate redis;
    private final MarketQuotePolicy policy;
    private final Map<Result, Counter> results = new EnumMap<>(Result.class);
    private final Map<MarketQuotePolicy.Status, Counter> qualifications =
            new EnumMap<>(MarketQuotePolicy.Status.class);

    public SourceMarketStateWriter(StringRedisTemplate redis, MarketQuotePolicy policy, MeterRegistry registry) {
        this.redis = redis;
        this.policy = policy;
        for (Result result : Result.values()) {
            results.put(result, registry.counter("collector.source.quote.write", "result", result.name()));
        }
        for (var status : MarketQuotePolicy.Status.values()) {
            qualifications.put(status, registry.counter("collector.source.quote.qualification", "status", status.name()));
        }
    }

    public Result write(TradeEvent event) {
        long now = System.currentTimeMillis();
        var assessment = policy.assess(event.getEventTime(), event.getPrice(), event.getDqScore(), now);
        qualifications.get(assessment.status()).increment();
        String source = event.getSourceExchange();
        String symbol = event.getSymbol();
        List<String> keys = new ArrayList<>(List.of(
                RedisKeys.buildMarketSourceStateKey(source, symbol),
                RedisKeys.buildMarketSourcePriceKey(source, symbol),
                RedisKeys.buildMarketSourceDqKey(source, symbol),
                RedisKeys.buildSourceLastSeenKey(source, symbol),
                RedisKeys.buildSourceLastSeenKey(source)));
        if (event.getSourceSymbol() != null && !event.getSourceSymbol().isBlank()) {
            String aliasHeartbeat = RedisKeys.buildSourceLastSeenKey(source, event.getSourceSymbol().trim());
            if (!keys.contains(aliasHeartbeat)) {
                keys.add(aliasHeartbeat);
            }
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        if (assessment.current()) {
            payload.put("symbol", symbol);
            payload.put("sourceSymbol", event.getSourceSymbol());
            payload.put("source", source);
            payload.put("price", event.getPrice());
            payload.put("dqScore", event.getDqScore());
            payload.put("latencyMs", event.getLatencyMs());
            payload.put("eventTime", event.getEventTime());
            payload.put("ingestTime", now);
            payload.put("eventId", event.resolvedEventId());
            payload.put("validUntil", assessment.validUntil());
            payload.put("availability", QuoteAvailability.AVAILABLE);
            payload.put("generatedAt", now);
        }
        try {
            Long code = redis.execute(UPDATE, keys, assessment.current() ? "1" : "0",
                    String.valueOf(event.getEventTime()), String.valueOf(assessment.validUntil()),
                    JsonUtil.toJson(payload), String.valueOf(event.getPrice()), String.valueOf(event.getDqScore()),
                    String.valueOf(HEARTBEAT_TTL_MS));
            Result result = code == null ? Result.ERROR : switch (code.intValue()) {
                case 0 -> Result.OUT_OF_ORDER;
                case 1 -> Result.UPDATED;
                case 2 -> Result.INELIGIBLE;
                case 3 -> Result.EXPIRED_IN_TRANSIT;
                default -> Result.ERROR;
            };
            if (result == Result.ERROR) {
                throw new IllegalStateException("Source quote update returned no recognized result");
            }
            results.get(result).increment();
            return result;
        } catch (RuntimeException failure) {
            results.get(Result.ERROR).increment();
            throw failure;
        }
    }

    public enum Result { UPDATED, OUT_OF_ORDER, INELIGIBLE, EXPIRED_IN_TRANSIT, ERROR }
}
