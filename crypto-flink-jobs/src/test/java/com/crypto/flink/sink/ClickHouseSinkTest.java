package com.crypto.flink.sink;

import com.crypto.common.entity.KlineData;
import com.crypto.common.lineage.MarketDataJdbc;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class ClickHouseSinkTest {

    @Test
    void legacyProjectionUsesTheSameMeasuredPrecisionAndSourceRevision() throws Exception {
        PreparedStatement statement = mock(PreparedStatement.class);
        MarketDataJdbc.bindLegacy(statement, bar());
        verify(statement).setBigDecimal(8, new BigDecimal("10.12345679"));
        verify(statement).setLong(12, 42L);
    }

    @Test
    void absentOrOverflowingMeasurementsAreRejectedInsteadOfDefaultedOrClamped() {
        PreparedStatement statement = mock(PreparedStatement.class);
        assertThrows(IllegalArgumentException.class,
                () -> MarketDataJdbc.bindLegacy(statement, bar().toBuilder().volume(null).build()));
        assertThrows(IllegalArgumentException.class, () -> MarketDataJdbc.bindLegacy(statement,
                bar().toBuilder().open(new BigDecimal("10000000000")).high(new BigDecimal("10000000000")).build()));
        verifyNoInteractions(statement);
    }

    private static KlineData bar() {
        var start = LocalDateTime.of(2026, 12, 1, 10, 0);
        var price = new BigDecimal("10.123456789");
        return KlineData.builder().symbol("BTC-USDT").interval("1m").sourceVersion(42L)
                .openTime(start).closeTime(start.plusMinutes(1))
                .open(price).high(price).low(price).close(price)
                .volume(BigDecimal.ONE).quoteVolume(price).trades(1).build();
    }
}
