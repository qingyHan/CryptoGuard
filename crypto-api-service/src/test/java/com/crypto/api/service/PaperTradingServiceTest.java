package com.crypto.api.service;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.PaperTradingBarRequest;
import com.crypto.api.dto.PaperTradingRealtimeFeedRequest;
import com.crypto.api.service.support.PaperTradingEngine;
import com.crypto.api.service.support.PaperTradingPersistenceService;
import com.crypto.api.service.support.PaperTradingRealtimeFeedSource;
import com.crypto.api.service.support.PaperTradingSnapshot;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("PaperTradingService")
@ExtendWith(MockitoExtension.class)
class PaperTradingServiceTest {

    @Mock
    private PaperTradingPersistenceService persistenceService;

    @Mock
    private PaperTradingRealtimeFeedSource realtimeFeedSource;

    @Test
    @DisplayName("实时 feed 从只读行情源构造 Bar，并只保存 advisory 模拟快照")
    void feedRealtime_shouldUseReadOnlyFeedSourceAndPersistAdvisorySnapshot() {
        PaperTradingEngine engine = PaperTradingEngine.start(
                "paper-realtime", "BTC-USDT", "MACD", params());
        when(persistenceService.loadEngine("paper-realtime")).thenReturn(engine);
        when(realtimeFeedSource.latestBar(eq("BTC-USDT"), eq("1m"), any(), eq("MACD")))
                .thenReturn(PaperTradingBarRequest.builder()
                        .timestamp(1_000L)
                        .open(new BigDecimal("100"))
                        .close(new BigDecimal("101"))
                        .signal("BUY")
                        .signalLabel("MODEL BUY")
                        .feedMode("REALTIME")
                        .interval("1m")
                        .signalSource("MODEL")
                        .dataSource("REALTIME_KLINE")
                        .dataFreshnessMs(250L)
                        .build());

        PaperTradingService service = new PaperTradingService(persistenceService, realtimeFeedSource);
        PaperTradingSnapshot snapshot = service.feedRealtime(
                "paper-realtime",
                PaperTradingRealtimeFeedRequest.builder().interval("1m").build());

        assertThat(snapshot.isAdvisoryOnly()).isTrue();
        assertThat(snapshot.getFeedMode()).isEqualTo("REALTIME");
        assertThat(snapshot.getSignalSource()).isEqualTo("MODEL");
        assertThat(snapshot.getSignal()).isEqualTo("BUY");
        assertThat(snapshot.getDataSource()).isEqualTo("REALTIME_KLINE");
        assertThat(snapshot.getDataFreshnessMs()).isEqualTo(250L);
        assertThat(snapshot.getLastBarTimestamp()).isEqualTo(1_000L);

        ArgumentCaptor<PaperTradingSnapshot> snapshotCaptor = ArgumentCaptor.forClass(PaperTradingSnapshot.class);
        verify(persistenceService).saveSnapshot(snapshotCaptor.capture());
        assertThat(snapshotCaptor.getValue()).isSameAs(snapshot);
    }

    private BacktestParams params() {
        return BacktestParams.builder()
                .symbol("BTC-USDT")
                .strategyType("MACD")
                .interval("1m")
                .startTime(1_000L)
                .endTime(2_000L)
                .initialCash(new BigDecimal("10000"))
                .feeRate(BigDecimal.ZERO)
                .slippageBps(0)
                .positionSize(BigDecimal.ONE)
                .build();
    }
}
