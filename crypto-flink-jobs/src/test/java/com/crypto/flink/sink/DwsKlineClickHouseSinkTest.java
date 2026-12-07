package com.crypto.flink.sink;

import com.crypto.common.entity.KlineData;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DwsKlineClickHouseSinkTest {

    @Test
    void writingAnOldBarNeverCreatesANewRevisionFromItsWriteTime() throws Exception {
        PreparedStatement statement = mock(PreparedStatement.class);
        java.sql.Connection connection = mock(java.sql.Connection.class);
        when(statement.getConnection()).thenReturn(connection);
        when(connection.createArrayOf(anyString(), any(Object[].class))).thenReturn(mock(java.sql.Array.class));
        var writer = new DwsKlineClickHouseSink.DwsKlineSinkWriter("jdbc:unused", "synthetic", "dws_kline_1m", null);
        KlineData old = bar().toBuilder().sourceVersion(41L).insertTime(LocalDateTime.of(2099, 1, 1, 0, 0)).build();
        writer.bindRow(statement, old);
        verify(statement).setLong(11, 41L);
        verify(statement).setString(1, "BTC-USDT");
    }

    @Test
    void incompleteAndMisroutedBarsFailBeforeAnyJdbcValuesAreBound() {
        PreparedStatement statement = mock(PreparedStatement.class);
        var writer = new DwsKlineClickHouseSink.DwsKlineSinkWriter("jdbc:unused", "synthetic", "dws_kline_1m", null);
        assertThrows(IllegalArgumentException.class, () -> writer.bindRow(statement, bar().toBuilder().sourceVersion(null).build()));
        assertThrows(IllegalArgumentException.class, () -> writer.bindRow(statement, bar().toBuilder().interval("5m").build()));
        assertThrows(IllegalArgumentException.class, () -> writer.bindRow(statement, bar().toBuilder().quoteVolume(null).build()));
        verifyNoInteractions(statement);
    }

    private static KlineData bar() {
        var start = LocalDateTime.of(2026, 12, 1, 10, 0);
        return KlineData.builder().symbol("BTC-USDT").interval("1m").sourceVersion(42L)
                .openTime(start).closeTime(start.plusMinutes(1))
                .open(BigDecimal.TEN).high(BigDecimal.TEN).low(BigDecimal.TEN).close(BigDecimal.TEN)
                .volume(BigDecimal.ONE).quoteVolume(BigDecimal.TEN).trades(1).build();
    }
}
