package com.crypto.flink.sink;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.TradeDlqEnvelope;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.JsonUtil;
import com.crypto.flink.config.ClickHouseJdbcUtils;
import com.crypto.flink.job.TradeIngestJob;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TradeClickHouseSinkTest {

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void canonicalAndLegacyWritesPreserveEveryTradeAndRetryProjectionFailures(boolean failProjection) throws Exception {
        String url = "jdbc:clickhouse://synthetic-verification/unused";
        Connection canonical = mock(Connection.class);
        Connection legacy = mock(Connection.class);
        Connection retry = mock(Connection.class);
        PreparedStatement rawRows = mock(PreparedStatement.class);
        PreparedStatement legacyRows = mock(PreparedStatement.class);
        PreparedStatement retriedRows = mock(PreparedStatement.class);
        when(canonical.prepareStatement(startsWith("INSERT INTO ods_trade_raw"))).thenReturn(rawRows);
        when(legacy.prepareStatement(startsWith("INSERT INTO trade_details"))).thenReturn(legacyRows);
        when(retry.prepareStatement(startsWith("INSERT INTO trade_details"))).thenReturn(retriedRows);
        if (failProjection) {
            doThrow(new SQLException("synthetic projection outage")).when(legacyRows).executeBatch();
        }

        try (var jdbc = mockStatic(ClickHouseJdbcUtils.class)) {
            jdbc.when(() -> ClickHouseJdbcUtils.connectionProperties("")).thenReturn(new Properties());
            jdbc.when(() -> ClickHouseJdbcUtils.openConnection(eq(url), any(Properties.class)))
                    .thenReturn(canonical, legacy, retry);
            try (var writer = new TradeClickHouseSink.TradeClickHouseSinkWriter(url, "", null)) {
                for (long id : new long[]{1L, 2L}) {
                    TradeEvent event = validEvent(120L);
                    event.setSourceExchange("binance");
                    event.setSourceSymbol("BTCUSDT");
                    event.setTradeId(id);
                    writer.write(event, null);
                }
                if (failProjection) {
                    assertThrows(IllegalStateException.class, () -> writer.flush(false));
                    verify(legacyRows).close();
                    verify(legacy).close();
                }
                writer.flush(false);
                writer.flush(false); // 已确认批次清空，空刷新不得重复发送。

                int attempts = failProjection ? 2 : 1;
                verify(rawRows, times(attempts)).executeBatch();
                verify(rawRows, times(attempts)).setString(6, "1");
                verify(rawRows, times(attempts)).setString(6, "2");
                PreparedStatement completed = failProjection ? retriedRows : legacyRows;
                verify(completed).executeBatch();
                verify(completed).setLong(3, 1L);
                verify(completed).setLong(3, 2L);
                var order = inOrder(rawRows, legacyRows);
                order.verify(rawRows).executeBatch();
                order.verify(legacyRows).executeBatch();
            }
        }
    }

    @Test
    void acceptsTheLargestClickHouseUInt32LatencyWithoutIntOverflow() {
        TradeEvent event = validEvent(0xFFFF_FFFFL);

        assertTrue(TradeClickHouseSink.isPersistable(event));
    }

    @Test
    void rejectsLatencyThatCannotBeStoredAsClickHouseUInt32() {
        TradeEvent event = validEvent(0x1_0000_0000L);

        assertFalse(TradeClickHouseSink.isPersistable(event));
    }

    @Test
    void acceptsTheLastDateTimeSecondAndRejectsOverflowInEitherStoredTimestamp() {
        long lastMillis = Instant.parse("2106-02-07T06:28:15.999Z").toEpochMilli();
        TradeEvent event = validEvent(120L);
        event.setEventTime(lastMillis);
        event.setIngestTime(lastMillis);
        assertTrue(TradeClickHouseSink.isPersistable(event));

        event.setIngestTime(lastMillis + 1);
        assertFalse(TradeClickHouseSink.isPersistable(event));

        event.setIngestTime(lastMillis);
        event.setEventTime(lastMillis + 1);
        assertFalse(TradeClickHouseSink.isPersistable(event));
    }

    @Test
    void roundsPriceScaleToClickHouseStoragePrecision() {
        TradeEvent event = validEvent(120L, new BigDecimal("65000.123456789"));

        assertTrue(TradeClickHouseSink.isPersistable(event));
    }

    @Test
    void acceptsDqScoreWithAdditionalPrecision() {
        TradeEvent event = validEvent(120L, new BigDecimal("65000.12"), new BigDecimal("0.12345"));

        assertTrue(TradeClickHouseSink.isPersistable(event));
    }

    @Test
    void tradeIdForStorageFallsBackToSourceTradeIdForNonNumericExchangeIds() {
        TradeEvent numeric = TradeEvent.builder().tradeId(987654321L).sourceTradeId("987654321").build();
        TradeEvent bybitUuid = TradeEvent.builder()
                .sourceExchange("BYBIT")
                .sourceTradeId("20f43950-d8dd-5b31-9112-a178eb6023af")
                .build();
        TradeEvent missing = TradeEvent.builder().sourceTradeId("  ").build();

        assertEquals("987654321", TradeClickHouseSink.tradeIdForStorage(numeric));
        assertEquals("20f43950-d8dd-5b31-9112-a178eb6023af", TradeClickHouseSink.tradeIdForStorage(bybitUuid));
        assertEquals("", TradeClickHouseSink.tradeIdForStorage(missing));
    }

    @ParameterizedTest
    @ValueSource(strings = {KafkaTopics.CRYPTO_TRADES, "crypto-trades-stage"})
    void invalidTradesAreWrappedIntoReplayableDlqEnvelopes(String sourceTopic) {
        TradeEvent event = validEvent(0x1_0000_0000L);
        event.setSourceExchange("BYBIT");
        event.setSourceSymbol("BTCUSDT");
        event.setSourceTradeId("20f43950-d8dd-5b31-9112-a178eb6023af");

        String dlqJson = TradeIngestJob.toDlqEnvelopeJson(event, sourceTopic, 1_710_000_005_000L);
        TradeDlqEnvelope envelope = JsonUtil.fromJsonOrThrow(dlqJson, TradeDlqEnvelope.class);

        assertTrue(envelope.isReplayable(sourceTopic));
        assertEquals(KafkaTopics.CRYPTO_TRADES.equals(sourceTopic), envelope.isReplayable(KafkaTopics.CRYPTO_TRADES));
        assertFalse(envelope.isReplayable("unrelated-topic"));
        assertEquals("BTC-USDT", envelope.getOriginalKey());
        assertEquals(TradeEvent.stableEventId(event), envelope.getEventId());
        TradeEvent payload = JsonUtil.fromJsonOrThrow(envelope.getPayload(), TradeEvent.class);
        assertEquals("20f43950-d8dd-5b31-9112-a178eb6023af", payload.getSourceTradeId());
    }

    private static TradeEvent validEvent(long latencyMs) {
        return validEvent(latencyMs, new BigDecimal("65000.12"));
    }

    private static TradeEvent validEvent(long latencyMs, BigDecimal price) {
        return validEvent(latencyMs, price, null);
    }

    private static TradeEvent validEvent(long latencyMs, BigDecimal price, BigDecimal dqScore) {
        return TradeEvent.builder()
                .symbol("BTC-USDT")
                .eventTime(1_710_000_000_000L)
                .tradeTime(1_710_000_000_000L)
                .price(price)
                .quantity(new BigDecimal("0.05"))
                .latencyMs(latencyMs)
                .dqScore(dqScore)
                .build();
    }
}
