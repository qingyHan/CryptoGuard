package com.crypto.flink.job;

import com.crypto.common.entity.KlineData;
import com.crypto.flink.model.FeatureSnapshot;
import com.crypto.flink.sink.FeatureSnapshotClickHouseSink;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FeatureSnapshotJobTest {

    @Test
    void sinkSqlShouldTargetFullAdsContract() {
        assertEquals(
                "INSERT INTO ads_feature_snapshot_1m "
                        + "(std_symbol, timeframe, ts, rsi, macd, vol, macd_ratio, realized_volatility_20, trend, "
                        + "feature_version, source_window_start, source_window_end, lookback_bars, feature_set_hash, "
                        + "closed_at, available_at, feature_spec_digest) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                FeatureSnapshotClickHouseSink.INSERT_SQL);
    }

    @Test
    void toFeatureSnapshotShouldBuildCanonicalRealtimeRecord() {
        List<KlineData> klines = risingKlines(122);

        FeatureSnapshot snapshot = FeatureSnapshotJob.toFeatureSnapshot(klines, 40, "technical-1m");

        assertNotNull(snapshot);
        assertEquals("BTC-USDT", snapshot.getStdSymbol());
        assertEquals("1m", snapshot.getTimeframe());
        assertEquals(LocalDateTime.of(2026, 4, 16, 12, 1), snapshot.getTs());
        assertEquals(LocalDateTime.of(2026, 4, 16, 10, 2), snapshot.getSourceWindowStart());
        assertEquals(120, snapshot.getLookbackBars());
        assertEquals("technical-1m", snapshot.getFeatureVersion());
        assertEquals(new BigDecimal("88.12345679"), snapshot.getVol());
        assertTrue(snapshot.getRsi().compareTo(new BigDecimal("50")) > 0);
        assertTrue(snapshot.getMacd().compareTo(BigDecimal.ZERO) > 0);
        assertNotNull(snapshot.getMacdRatio());
        assertNotNull(snapshot.getRealizedVolatility20());
        assertEquals(FeatureSnapshotJob.FEATURE_SPEC_DIGEST, snapshot.getFeatureSpecDigest());
        assertEquals(snapshot.getClosedAt(), snapshot.getSourceWindowEnd());
        assertTrue(!snapshot.getAvailableAt().isBefore(snapshot.getClosedAt()));
        assertEquals("UP", snapshot.getTrend());
        assertEquals(64, snapshot.getFeatureSetHash().length());
    }

    @Test
    void toFeatureSnapshotShouldReturnNullUntilEnoughBarsArrive() {
        assertNull(FeatureSnapshotJob.toFeatureSnapshot(risingKlines(12), 40, "technical-1m"));
    }

    @Test
    void toFeatureSnapshotShouldRejectDiscontinuousRecentBars() {
        List<KlineData> klines = risingKlines(122);
        klines.remove(20);

        assertNull(FeatureSnapshotJob.toFeatureSnapshot(klines, 40, "technical-1m"));
    }

    @Test
    void toFeatureSnapshotShouldRecoverAfterThirtyContinuousBarsFollowingGap() {
        List<KlineData> klines = risingKlines(140);
        klines.remove(5);

        FeatureSnapshot snapshot = FeatureSnapshotJob.toFeatureSnapshot(
                klines,
                40,
                "technical-1m");

        assertNotNull(snapshot);
        assertEquals(120, snapshot.getLookbackBars());
        assertEquals(LocalDateTime.of(2026, 4, 16, 10, 20), snapshot.getSourceWindowStart());
    }

    @Test
    void featureWindowShouldSortDeduplicateAndTrim() {
        FeatureSnapshotJob.FeatureWindow window = new FeatureSnapshotJob.FeatureWindow();
        List<KlineData> klines = risingKlines(35);
        window.add(klines.get(2), 30);
        window.add(klines.get(0), 30);
        window.add(klines.get(1), 30);
        KlineData replacement = KlineData.builder()
                .symbol("BTCUSDT")
                .interval("1m")
                .openTime(LocalDateTime.of(2026, 4, 16, 10, 1))
                .closeTime(LocalDateTime.of(2026, 4, 16, 10, 1, 59))
                .open(new BigDecimal("200"))
                .high(new BigDecimal("201"))
                .low(new BigDecimal("199"))
                .close(new BigDecimal("200"))
                .volume(new BigDecimal("88.123456789"))
                .quoteVolume(new BigDecimal("1000.00"))
                .trades(10)
                .build();
        window.add(replacement, 30);
        for (int i = 3; i < klines.size(); i++) {
            window.add(klines.get(i), 30);
        }

        List<KlineData> ordered = window.toKlines();
        assertEquals(30, ordered.size());
        assertEquals(LocalDateTime.of(2026, 4, 16, 10, 5), ordered.get(0).getOpenTime());
        assertEquals(LocalDateTime.of(2026, 4, 16, 10, 34), ordered.get(29).getOpenTime());
    }

    @Test
    void parseTimeframesShouldFallbackAndDeduplicate() {
        assertEquals(Set.of("1m"), FeatureSnapshotJob.parseTimeframes(""));
        assertEquals(Set.of("1m", "5m"), FeatureSnapshotJob.parseTimeframes("1m, 5m,1m"));
    }

    @Test
    void resolveFeatureVersionShouldMatchApiRegistryConvention() {
        assertEquals("technical-1m", FeatureSnapshotJob.resolveFeatureVersion("technical-1m", "1m"));
        assertEquals("technical-5m", FeatureSnapshotJob.resolveFeatureVersion("technical-1m", "5m"));
        assertEquals("technical.5m", FeatureSnapshotJob.resolveFeatureVersion("technical", "5m"));
    }

    private List<KlineData> risingKlines(int count) {
        List<KlineData> klines = new ArrayList<>();
        LocalDateTime start = LocalDateTime.of(2026, 4, 16, 10, 0);
        for (int i = 0; i < count; i++) {
            BigDecimal close = new BigDecimal(100 + i);
            klines.add(KlineData.builder()
                    .symbol("BTCUSDT")
                    .interval("1m")
                    .openTime(start.plusMinutes(i))
                    .closeTime(start.plusMinutes(i).plusSeconds(59))
                    .open(close)
                    .high(close.add(BigDecimal.ONE))
                    .low(close.subtract(BigDecimal.ONE))
                    .close(close)
                    .volume(new BigDecimal("88.123456789"))
                    .quoteVolume(new BigDecimal("1000.00"))
                    .trades(10)
                    .build());
        }
        return klines;
    }
}
