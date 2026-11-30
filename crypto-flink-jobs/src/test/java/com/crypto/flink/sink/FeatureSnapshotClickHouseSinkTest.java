package com.crypto.flink.sink;

import com.crypto.flink.model.FeatureSnapshot;
import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class FeatureSnapshotClickHouseSinkTest {
    @Test
    void nullableModelInputsRemainNullAndMeasuredZeroRemainsZero() throws SQLException {
        PreparedStatement statement = mock(PreparedStatement.class);
        FeatureSnapshot snapshot = snapshot();
        new FeatureSnapshotClickHouseSink.FeatureSnapshotSinkWriter("jdbc:unused", "synthetic", null)
                .bindRow(statement, snapshot);
        verify(statement).setBigDecimal(4, BigDecimal.ZERO);
        verify(statement).setBigDecimal(5, BigDecimal.ZERO);
        verify(statement).setBigDecimal(6, BigDecimal.ZERO);
        verify(statement).setNull(7, Types.DECIMAL);
        verify(statement).setNull(8, Types.DECIMAL);
    }

    @Test
    void absentRequiredMeasurementsFailBeforeBindingAnySqlValues() {
        PreparedStatement statement = mock(PreparedStatement.class);
        FeatureSnapshot snapshot = snapshot();
        snapshot.setVol(null);
        FeatureSnapshotClickHouseSink.FeatureSnapshotSinkWriter writer =
                new FeatureSnapshotClickHouseSink.FeatureSnapshotSinkWriter("jdbc:unused", "synthetic", null);
        assertThrows(SQLException.class, () -> writer.bindRow(statement, snapshot));
        verifyNoInteractions(statement);
    }

    @Test
    void aMissingObservationTimeCannotBecomeTheSinkClockTime() {
        PreparedStatement statement = mock(PreparedStatement.class);
        FeatureSnapshot snapshot = snapshot();
        snapshot.setTs(null);
        FeatureSnapshotClickHouseSink.FeatureSnapshotSinkWriter writer =
                new FeatureSnapshotClickHouseSink.FeatureSnapshotSinkWriter("jdbc:unused", "synthetic", null);
        assertThrows(SQLException.class, () -> writer.bindRow(statement, snapshot));
        verifyNoInteractions(statement);
    }

    private FeatureSnapshot snapshot() {
        LocalDateTime start = LocalDateTime.of(2026, 4, 30, 10, 0);
        return FeatureSnapshot.builder().stdSymbol("BTC-USDT").timeframe("5m").ts(start)
                .rsi(BigDecimal.ZERO).macd(BigDecimal.ZERO).vol(BigDecimal.ZERO).trend("FLAT")
                .featureVersion("technical-5m").sourceWindowStart(start.minusMinutes(595))
                .sourceWindowEnd(start.plusMinutes(5)).lookbackBars(120).featureSetHash("a".repeat(64))
                .closedAt(start.plusMinutes(5)).availableAt(start.plusMinutes(5)).build();
    }
}
