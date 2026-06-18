package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import com.crypto.api.dto.FeatureSnapshotRecord;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.repository.FeatureModelRepository;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.entity.KlineData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static com.crypto.api.testsupport.MockitoGenericSupport.listCaptor;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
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
    void buildFeatureSnapshotsShouldNormalizeSymbolAndClampNegativeVolume() {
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
        when(clickHouseRepository.queryCanonicalKlineData(eq("BTC-USDT"), eq("1m"), isNull(), isNull(), eq(40)))
                .thenReturn(buildKlines(latestTime, new BigDecimal("-5")));
        when(featureModelRepository.existsFeatureSnapshot("BTC-USDT", "1m", latestTime)).thenReturn(false);

        scheduler.buildFeatureSnapshots();

        ArgumentCaptor<List<FeatureSnapshotRecord>> captor = listCaptor();
        verify(featureModelRepository).insertFeatureSnapshots(captor.capture());
        FeatureSnapshotRecord record = captor.getValue().getFirst();
        assertNotNull(record);
        assertEquals("BTC-USDT", record.stdSymbol());
        assertEquals("1m", record.timeframe());
        assertEquals(latestTime, record.ts());
        assertEquals(new BigDecimal("0E-8"), record.vol());
        assertEquals("technical-1m-v1", record.featureVersion());
        assertEquals(latestTime.minusMinutes(39), record.sourceWindowStart());
        assertEquals(40, record.lookbackBars());
        assertEquals(64, record.featureSetHash().length());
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
        when(clickHouseRepository.queryCanonicalKlineData(eq("BTC-USDT"), eq("1m"), isNull(), isNull(), eq(40)))
                .thenReturn(buildKlines(latestTime, new BigDecimal("100")));
        when(featureModelRepository.existsFeatureSnapshot("BTC-USDT", "1m", latestTime)).thenReturn(true);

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
        when(clickHouseRepository.queryCanonicalKlineData(eq("BTC-USDT"), eq("1m"), isNull(), isNull(), eq(40)))
                .thenReturn(buildKlines(latestTime, new BigDecimal("100")));
        when(clickHouseRepository.queryCanonicalKlineData(eq("BTC-USDT"), eq("5m"), isNull(), isNull(), eq(40)))
                .thenReturn(buildKlines(latestTime, new BigDecimal("120")));
        when(featureModelRepository.existsFeatureSnapshot("BTC-USDT", "1m", latestTime)).thenReturn(false);
        when(featureModelRepository.existsFeatureSnapshot("BTC-USDT", "5m", latestTime)).thenReturn(false);

        scheduler.buildFeatureSnapshots();

        ArgumentCaptor<List<FeatureSnapshotRecord>> captor = listCaptor();
        verify(featureModelRepository).insertFeatureSnapshots(captor.capture());
        List<String> timeframes = captor.getValue().stream()
                .map(FeatureSnapshotRecord::timeframe)
                .toList();
        assertEquals(List.of("1m", "5m"), timeframes);
    }

    private List<KlineData> buildKlines(LocalDateTime latestOpenTime, BigDecimal latestVolume) {
        List<KlineData> klines = new ArrayList<>();
        LocalDateTime start = latestOpenTime.minusMinutes(39);
        for (int i = 0; i < 40; i++) {
            LocalDateTime openTime = start.plusMinutes(i);
            klines.add(KlineData.builder()
                    .symbol("BTC-USDT")
                    .interval("1m")
                    .openTime(openTime)
                    .closeTime(openTime.plusSeconds(59))
                    .open(BigDecimal.valueOf(100 + i))
                    .high(BigDecimal.valueOf(101 + i))
                    .low(BigDecimal.valueOf(99 + i))
                    .close(BigDecimal.valueOf(100 + i))
                    .volume(i == 39 ? latestVolume : BigDecimal.valueOf(10 + i))
                    .quoteVolume(BigDecimal.valueOf(1000 + i))
                    .trades(10 + i)
                    .build());
        }
        return klines;
    }
}
