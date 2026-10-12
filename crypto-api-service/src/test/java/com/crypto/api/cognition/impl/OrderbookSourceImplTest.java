package com.crypto.api.cognition.impl;

import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.common.entity.DepthEvent;
import com.crypto.common.entity.OrderBookLevel;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderbookSourceImplTest {
    @Mock StringRedisTemplate redis;
    @Mock ValueOperations<String, String> valueOps;
    private final ObjectMapper json = new ObjectMapper();
    private static final Instant NOW = Instant.parse("2026-09-19T00:00:01Z");
    private static final String KEY = "market:depth:binance:BTC-USDT";
    private OrderbookSourceImpl source;

    @BeforeEach
    void setUp() {
        lenient().when(redis.opsForValue()).thenReturn(valueOps);
        source = new OrderbookSourceImpl(redis, json, 15000, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private MarketEvent event() {
        return MarketEvent.builder().symbol("BTC-USDT")
                .triggerTime(LocalDateTime.ofInstant(NOW, ZoneOffset.UTC)).build();
    }

    private DepthEvent depth() {
        return DepthEvent.builder().symbol("BTC-USDT").sourceSymbol("BTCUSDT").exchange("binance")
                .eventTime(NOW.toEpochMilli() - 1000).eventTimeSource("EXCHANGE")
                .ingestTime(NOW.toEpochMilli() - 500).lastUpdateId(42L)
                .bids(List.of(level("100", "2"))).asks(List.of(level("101", "1"))).build();
    }

    private OrderBookLevel level(String price, String quantity) {
        return new OrderBookLevel(new BigDecimal(price), new BigDecimal(quantity));
    }

    private Map<String, Object> read(DepthEvent depth, MarketEvent anchor) throws Exception {
        when(valueOps.get(KEY)).thenReturn(json.writeValueAsString(depth));
        return source.latestNear(anchor);
    }

    @Test
    void serializesTheContractConsumedByPython() throws Exception {
        var expected = json.readTree(getClass().getResourceAsStream("/contracts/orderbook-evidence.json"));
        assertThat(json.readTree(json.writeValueAsString(read(depth(), event())))).isEqualTo(expected);
    }

    @Test
    void receivedClockNeverBecomesExchangeOrAvailabilityTime() throws Exception {
        DepthEvent depth = depth();
        depth.setEventTimeSource("RECEIVED");
        depth.setEventTime(depth.getIngestTime());
        assertThat(read(depth, event())).containsEntry("available", true)
                .containsEntry("observedAt", null).containsEntry("availableAt", null)
                .containsEntry("timeSource", "RECEIVED");
    }

    @Test
    void latestQueryFreezesTimeAfterRedisReadInsteadOfRejectingNewlyArrivedSnapshot() throws Exception {
        Clock changingClock = mock(Clock.class);
        boolean[] readCompleted = {false};
        when(changingClock.millis()).thenAnswer(ignored -> NOW.toEpochMilli() - (readCompleted[0] ? 0 : 1000));
        when(valueOps.get(KEY)).thenAnswer(ignored -> {
            readCompleted[0] = true;
            return json.writeValueAsString(depth());
        });
        var latestSource = new OrderbookSourceImpl(redis, json, 15000, changingClock);
        assertThat(latestSource.latestNear(MarketEvent.builder().symbol("BTC-USDT").build()))
                .containsEntry("available", true).containsEntry("retrievedAt", NOW.toString());
    }

    @Test
    void missingOrMalformedSnapshotNeverCreatesLevels() {
        for (String payload : List.of("", "null", "{broken")) {
            when(valueOps.get(KEY)).thenReturn(payload);
            assertThat(source.latestNear(event())).containsEntry("available", false)
                    .doesNotContainKeys("bids", "asks", "liquidity");
        }
        when(valueOps.get(KEY)).thenReturn(null);
        assertThat(source.latestNear(event())).containsEntry("missingReason", "no_snapshot");
    }

    @Test
    void redisFailureRemainsFailure() {
        when(valueOps.get(KEY)).thenThrow(new IllegalStateException("redis unavailable"));
        assertThatThrownBy(() -> source.latestNear(event())).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void validatesBothIdentityAndEveryLevel() throws Exception {
        for (Consumer<DepthEvent> mutation : List.<Consumer<DepthEvent>>of(
                d -> d.setSymbol("ETH-USDT"), d -> d.setExchange("okx"))) {
            DepthEvent depth = depth();
            mutation.accept(depth);
            assertThat(read(depth, event())).containsEntry("available", false)
                    .containsEntry("missingReason", "scope_mismatch");
        }
        for (List<OrderBookLevel> bids : List.of(
                List.<OrderBookLevel>of(), List.of(level("101", "1")), List.of(level("102", "1")),
                List.of(level("100", "1"), level("100", "2")),
                List.of(level("99", "1"), level("100", "1")),
                List.of(level("100", "1"), level("99", "-1")))) {
            DepthEvent depth = depth();
            depth.setBids(bids);
            assertThat(read(depth, event())).containsEntry("missingReason", "invalid_snapshot");
        }
        DepthEvent depth = depth();
        depth.setAsks(List.of(level("102", "1"), level("101", "1")));
        assertThat(read(depth, event())).containsEntry("missingReason", "invalid_snapshot");
    }

    @Test
    void validatesMissingFutureAndInconsistentClocks() throws Exception {
        for (Consumer<DepthEvent> mutation : List.<Consumer<DepthEvent>>of(
                d -> d.setIngestTime(null), d -> d.setIngestTime(d.getEventTime() - 1),
                d -> d.setEventTimeSource("RECEIVED"))) {
            DepthEvent depth = depth();
            mutation.accept(depth);
            assertThat(read(depth, event())).containsEntry("missingReason", "invalid_time");
        }
        DepthEvent future = depth();
        future.setIngestTime(NOW.toEpochMilli() + 1);
        assertThat(read(future, event())).containsEntry("missingReason", "future_snapshot");
        DepthEvent unknown = depth();
        unknown.setEventTimeSource(null);
        assertThat(read(unknown, event())).containsEntry("missingReason", "unknown_time_source");
        var legacy = (com.fasterxml.jackson.databind.node.ObjectNode) json.valueToTree(depth());
        legacy.remove("eventTimeSource");
        when(valueOps.get(KEY)).thenReturn(legacy.toString());
        assertThat(source.latestNear(event())).containsEntry("timeSource", "UNKNOWN")
                .containsEntry("available", false);
    }

    @Test
    void respectsBothReadFreshnessAndEventAnchor() throws Exception {
        MarketEvent historical = MarketEvent.builder().symbol("BTC-USDT")
                .triggerTime(event().getTriggerTime().minusHours(1)).build();
        assertThat(read(depth(), historical)).containsEntry("missingReason", "snapshot_after_anchor");
        MarketEvent future = MarketEvent.builder().symbol("BTC-USDT")
                .triggerTime(event().getTriggerTime().plusSeconds(1)).build();
        assertThat(source.latestNear(future)).containsEntry("missingReason", "future_anchor");
        DepthEvent edge = depth();
        edge.setEventTime(NOW.toEpochMilli() - 15000);
        assertThat(read(edge, event())).containsEntry("available", true);
        edge.setEventTime(edge.getEventTime() - 1);
        assertThat(read(edge, event())).containsEntry("missingReason", "stale_snapshot");
    }

    @Test
    void invalidRequestAndConfigurationDoNotReadRedis() {
        assertThat(source.latestNear(null)).isEmpty();
        assertThat(source.latestNear(MarketEvent.builder().symbol(" ").build())).isEmpty();
        assertThatThrownBy(() -> new OrderbookSourceImpl(redis, json, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
