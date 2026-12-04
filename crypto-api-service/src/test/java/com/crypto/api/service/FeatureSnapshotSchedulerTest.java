package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import com.crypto.common.analytics.TechnicalFeatureSnapshot;
import com.crypto.common.analytics.TechnicalFeatureSnapshotFactory;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.repository.FeatureModelRepository;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.entity.KlineData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertSame;
import static com.crypto.api.testsupport.MockitoGenericSupport.listCaptor;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FeatureSnapshotSchedulerTest {

    @Mock
    private ClickHouseRepository clickHouseRepository;

    @Mock
    private FeatureModelRepository featureModelRepository;

    private final ScheduledJobCoordinator immediateCoordinator = (jobName, action) -> {
        action.run();
        return true;
    };

    @Test
    void invalidConfiguredPeriodsReportFailureWithoutReadingThemOrLosingValidProgress() {
        ModelProperties properties = new ModelProperties();
        properties.setSymbols(List.of("BTC-USDT"));
        properties.setFeatureTimeframes(List.of(" 1m ", "4h", "1m", " "));
        LocalDateTime ts = LocalDateTime.of(2026, 4, 16, 20, 0);
        when(clickHouseRepository.queryCanonicalKlineData(eq("BTC-USDT"), eq("1m"), isNull(), isNull(), eq(120)))
                .thenReturn(buildKlines(ts, BigDecimal.ONE, 1));
        FeatureSnapshotScheduler scheduler = new FeatureSnapshotScheduler(
                clickHouseRepository, featureModelRepository, properties, immediateCoordinator);

        IllegalStateException failure = assertThrows(IllegalStateException.class, scheduler::buildFeatureSnapshots);

        assertEquals("Feature snapshot batch incomplete", failure.getMessage());
        verify(clickHouseRepository).queryCanonicalKlineData(eq("BTC-USDT"), eq("1m"), isNull(), isNull(), eq(120));
        verifyNoMoreInteractions(clickHouseRepository);
        ArgumentCaptor<List<TechnicalFeatureSnapshot>> captor = listCaptor();
        verify(featureModelRepository).insertFeatureSnapshots(captor.capture());
        assertEquals(List.of("1m"), captor.getValue().stream().map(TechnicalFeatureSnapshot::timeframe).toList());
    }

    @Test
    void partialBatchFailurePreservesIndependentProgressAndReportsFailureToCoordinator() {
        ModelProperties properties = new ModelProperties();
        properties.setEnabled(true);
        properties.setFeatureSnapshotEnabled(true);
        properties.setSymbols(List.of("BTC-USDT", "ETH-USDT"));
        properties.setFeatureTimeframes(List.of("1m"));
        LocalDateTime ts = LocalDateTime.of(2026, 4, 16, 20, 0);
        RuntimeException cause = new com.crypto.api.exception.ClickHouseQueryException(
                "canonical.kline.range", new org.springframework.dao.DataAccessResourceFailureException("unavailable"));
        when(clickHouseRepository.queryCanonicalKlineData(eq("BTC-USDT"), eq("1m"), isNull(), isNull(), eq(120)))
                .thenThrow(cause);
        when(clickHouseRepository.queryCanonicalKlineData(eq("ETH-USDT"), eq("1m"), isNull(), isNull(), eq(120)))
                .thenReturn(buildKlines(ts, new BigDecimal("100"), 1).stream()
                        .map(bar -> bar.toBuilder().symbol("ETH-USDT").build()).toList());
        FeatureSnapshotScheduler scheduler = new FeatureSnapshotScheduler(
                clickHouseRepository, featureModelRepository, properties, immediateCoordinator);

        IllegalStateException failure = assertThrows(IllegalStateException.class, scheduler::buildFeatureSnapshots);

        assertSame(cause, failure.getCause());
        ArgumentCaptor<List<TechnicalFeatureSnapshot>> captor = listCaptor();
        verify(featureModelRepository).insertFeatureSnapshots(captor.capture());
        assertEquals(List.of("ETH-USDT"), captor.getValue().stream().map(TechnicalFeatureSnapshot::stdSymbol).toList());
    }

    @Test
    void buildFeatureSnapshotsShouldNormalizeSymbolAndPreserveMeasuredZeroVolume() {
        ModelProperties properties = new ModelProperties();
        properties.setEnabled(true);
        properties.setFeatureSnapshotEnabled(true);
        properties.setFeatureLookbackBars(10);
        properties.setSymbols(List.of("btcusdt"));
        properties.setFeatureTimeframes(List.of("1m"));

        FeatureSnapshotScheduler scheduler = new FeatureSnapshotScheduler(
                clickHouseRepository,
                featureModelRepository,
                properties,
                immediateCoordinator);

        LocalDateTime latestTime = LocalDateTime.of(2026, 4, 16, 20, 0);
        when(clickHouseRepository.queryCanonicalKlineData(eq("BTC-USDT"), eq("1m"), isNull(), isNull(), eq(120)))
                .thenReturn(buildKlines(latestTime, BigDecimal.ZERO, 1));

        scheduler.buildFeatureSnapshots();

        ArgumentCaptor<List<TechnicalFeatureSnapshot>> captor = listCaptor();
        verify(featureModelRepository).insertFeatureSnapshots(captor.capture());
        TechnicalFeatureSnapshot record = captor.getValue().getFirst();
        assertNotNull(record);
        assertEquals("BTC-USDT", record.stdSymbol());
        assertEquals("1m", record.timeframe());
        assertEquals(latestTime, record.ts());
        assertEquals(new BigDecimal("0E-8"), record.vol());
        assertEquals("technical-1m", record.featureVersion());
        assertEquals(latestTime.minusMinutes(119), record.sourceWindowStart());
        assertEquals(120, record.lookbackBars());
        assertNotNull(record.macdRatio());
        assertNotNull(record.realizedVolatility20());
        assertEquals("1m", record.timeframe());
        assertEquals(64, record.featureSetHash().length());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "-5")
    void incompleteOrInvalidVolumeDoesNotBecomeAZeroMeasurement(String volume) {
        ModelProperties properties = new ModelProperties();
        properties.setSymbols(List.of("BTC-USDT"));
        properties.setFeatureTimeframes(List.of("1m"));
        LocalDateTime ts = LocalDateTime.of(2026, 4, 16, 20, 0);
        when(clickHouseRepository.queryCanonicalKlineData(eq("BTC-USDT"), eq("1m"), isNull(), isNull(), eq(120)))
                .thenReturn(buildKlines(ts, volume == null ? null : new BigDecimal(volume), 1));

        FeatureSnapshotScheduler scheduler = new FeatureSnapshotScheduler(
                clickHouseRepository, featureModelRepository, properties, immediateCoordinator);
        assertThrows(IllegalStateException.class, scheduler::buildFeatureSnapshots);
        verify(featureModelRepository, never()).insertFeatureSnapshots(any());
    }

    @Test
    void buildFeatureSnapshotsShouldSkipExistingSnapshotAfterNormalization() {
        ModelProperties properties = new ModelProperties();
        properties.setEnabled(true);
        properties.setFeatureSnapshotEnabled(true);
        properties.setFeatureLookbackBars(40);
        properties.setSymbols(List.of("BTCUSDT"));
        properties.setFeatureTimeframes(List.of("1m"));

        FeatureSnapshotScheduler scheduler = new FeatureSnapshotScheduler(
                clickHouseRepository,
                featureModelRepository,
                properties,
                immediateCoordinator);

        LocalDateTime latestTime = LocalDateTime.of(2026, 4, 16, 20, 0);
        when(clickHouseRepository.queryCanonicalKlineData(eq("BTC-USDT"), eq("1m"), isNull(), isNull(), eq(120)))
                .thenReturn(buildKlines(latestTime, new BigDecimal("100"), 1));
        when(featureModelRepository.isFeaturePublished(any())).thenReturn(true);

        scheduler.buildFeatureSnapshots();

        verify(featureModelRepository, never()).insertFeatureSnapshots(any());
    }

    @Test
    void buildFeatureSnapshotsShouldWriteConfiguredMultiTimeframes() {
        ModelProperties properties = new ModelProperties();
        properties.setEnabled(true);
        properties.setFeatureSnapshotEnabled(true);
        properties.setFeatureLookbackBars(40);
        properties.setSymbols(List.of("BTC-USDT"));
        properties.setFeatureTimeframes(List.of("1m", "5m"));

        FeatureSnapshotScheduler scheduler = new FeatureSnapshotScheduler(
                clickHouseRepository,
                featureModelRepository,
                properties,
                immediateCoordinator);

        LocalDateTime latestTime = LocalDateTime.of(2026, 4, 16, 20, 0);
        when(clickHouseRepository.queryCanonicalKlineData(eq("BTC-USDT"), eq("1m"), isNull(), isNull(), eq(120)))
                .thenReturn(buildKlines(latestTime, new BigDecimal("100"), 1));
        when(clickHouseRepository.queryCanonicalKlineData(eq("BTC-USDT"), eq("5m"), isNull(), isNull(), eq(40)))
                .thenReturn(buildKlines(latestTime, new BigDecimal("120"), 5));

        scheduler.buildFeatureSnapshots();

        ArgumentCaptor<List<TechnicalFeatureSnapshot>> captor = listCaptor();
        verify(featureModelRepository).insertFeatureSnapshots(captor.capture());
        List<String> timeframes = captor.getValue().stream()
                .map(TechnicalFeatureSnapshot::timeframe)
                .toList();
        assertEquals(List.of("1m", "5m"), timeframes);
    }

    @Test
    void correctedInputsAtAnExistingTimestampHaveTheirOwnPublicationIdentity() {
        ModelProperties properties = new ModelProperties();
        properties.setSymbols(List.of("BTC-USDT"));
        properties.setFeatureTimeframes(List.of("1m"));
        var candles = buildKlines(LocalDateTime.of(2026, 4, 16, 20, 0), BigDecimal.ONE, 1);
        var corrected = new ArrayList<>(candles);
        corrected.set(0, candles.getFirst().toBuilder().sourceVersion(500L).build());
        when(clickHouseRepository.queryCanonicalKlineData(eq("BTC-USDT"), eq("1m"), isNull(), isNull(), eq(120)))
                .thenReturn(candles, corrected);
        when(featureModelRepository.isFeaturePublished(any())).thenReturn(true, false);
        var scheduler = new FeatureSnapshotScheduler(clickHouseRepository, featureModelRepository, properties, immediateCoordinator);
        scheduler.buildFeatureSnapshots();
        scheduler.buildFeatureSnapshots();
        ArgumentCaptor<TechnicalFeatureSnapshot> inspected = ArgumentCaptor.forClass(TechnicalFeatureSnapshot.class);
        verify(featureModelRepository, org.mockito.Mockito.times(2)).isFeaturePublished(inspected.capture());
        org.junit.jupiter.api.Assertions.assertNotEquals(
                TechnicalFeatureSnapshotFactory.publicationId(inspected.getAllValues().get(0)),
                TechnicalFeatureSnapshotFactory.publicationId(inspected.getAllValues().get(1)));
        verify(featureModelRepository).insertFeatureSnapshots(List.of(inspected.getAllValues().get(1)));
    }

    private List<KlineData> buildKlines(LocalDateTime latestOpenTime, BigDecimal latestVolume, int intervalMinutes) {
        List<KlineData> klines = new ArrayList<>();
        LocalDateTime start = latestOpenTime.minusMinutes((120L - 1) * intervalMinutes);
        for (int i = 0; i < 120; i++) {
            LocalDateTime openTime = start.plusMinutes((long) i * intervalMinutes);
            klines.add(KlineData.builder()
                    .symbol("BTC-USDT")
                    .interval(intervalMinutes + "m")
                    .openTime(openTime)
                    .closeTime(openTime.plusMinutes(intervalMinutes).minusSeconds(1))
                    .open(BigDecimal.valueOf(100 + i))
                    .high(BigDecimal.valueOf(101 + i))
                    .low(BigDecimal.valueOf(99 + i))
                    .close(BigDecimal.valueOf(100 + i))
                    .volume(i == 119 ? latestVolume : BigDecimal.valueOf(10 + i))
                    .quoteVolume(BigDecimal.valueOf(1000 + i))
                    .trades(10 + i)
                    .sourceVersion((long) i + 1)
                    .sourceRevisions(intervalMinutes == 1 ? null : java.util.Map.of(
                            DateTimeUtil.utcDateTimeToTimestamp(openTime), (long) i + 1))
                    .build());
        }
        return klines;
    }
}
