package com.crypto.flink.sink;

import com.crypto.flink.model.FeatureSnapshot;
import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FeatureSnapshotClickHouseSinkTest {
    @Test
    void measuredZerosAndRevisionArraysReachTheCompleteJdbcContract() throws SQLException {
        PreparedStatement statement = mock(PreparedStatement.class);
        java.sql.Connection connection = mock(java.sql.Connection.class);
        java.sql.Array revisions = mock(java.sql.Array.class);
        when(statement.getConnection()).thenReturn(connection);
        when(connection.createArrayOf(eq("UInt64"), any(Object[].class))).thenReturn(revisions);
        new FeatureSnapshotClickHouseSink.FeatureSnapshotSinkWriter("jdbc:unused", "synthetic", null)
                .bindRow(statement, snapshot());
        verify(statement).setBigDecimal(4, BigDecimal.ZERO);
        verify(statement).setBigDecimal(5, BigDecimal.ZERO);
        verify(statement).setBigDecimal(6, BigDecimal.ZERO);
        verify(statement).setBigDecimal(7, BigDecimal.ZERO);
        verify(statement).setBigDecimal(8, BigDecimal.ZERO);
        verify(statement).setArray(18, revisions);
    }

    @Test
    void absentMeasurementsAndRevisionsFailBeforeAnyJdbcValuesAreBound() {
        PreparedStatement statement = mock(PreparedStatement.class);
        var writer = new FeatureSnapshotClickHouseSink.FeatureSnapshotSinkWriter("jdbc:unused", "synthetic", null);
        FeatureSnapshot absentVolume = snapshot();
        absentVolume.setVol(null);
        assertThrows(SQLException.class, () -> writer.bindRow(statement, absentVolume));
        FeatureSnapshot absentRatio = snapshot();
        absentRatio.setMacdRatio(null);
        assertThrows(SQLException.class, () -> writer.bindRow(statement, absentRatio));
        FeatureSnapshot absentRevision = snapshot();
        absentRevision.setSourceRevisions(null);
        assertThrows(SQLException.class, () -> writer.bindRow(statement, absentRevision));
        verifyNoInteractions(statement);
    }

    @Test
    void aMissingObservationTimeCannotBecomeTheSinkClockTime() {
        PreparedStatement statement = mock(PreparedStatement.class);
        FeatureSnapshot snapshot = snapshot();
        snapshot.setTs(null);
        assertThrows(SQLException.class, () ->
                new FeatureSnapshotClickHouseSink.FeatureSnapshotSinkWriter("jdbc:unused", "synthetic", null)
                        .bindRow(statement, snapshot));
        verifyNoInteractions(statement);
    }

    private FeatureSnapshot snapshot() {
        LocalDateTime start = LocalDateTime.of(2026, 4, 30, 10, 0);
        return FeatureSnapshot.builder().stdSymbol("BTC-USDT").timeframe("5m").ts(start)
                .rsi(BigDecimal.ZERO).macd(BigDecimal.ZERO).vol(BigDecimal.ZERO).trend("FLAT")
                .macdRatio(BigDecimal.ZERO).realizedVolatility20(BigDecimal.ZERO)
                .featureVersion("technical-5m.w120").sourceWindowStart(start.minusMinutes(595))
                .sourceWindowEnd(start.plusMinutes(5)).lookbackBars(120).featureSetHash("a".repeat(64))
                .closedAt(start.plusMinutes(5)).availableAt(start.plusMinutes(5)).featureSpecDigest("synthetic-spec")
                .sourceRevisions(java.util.stream.LongStream.rangeClosed(1, 120).boxed().toList()).build();
    }
}
