package com.crypto.api.service;

import com.crypto.api.config.PaperTradingAutoFeedProperties;
import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.PaperTradingBarRequest;
import com.crypto.api.service.support.PaperTradingEngine;
import com.crypto.api.service.support.PaperTradingPersistenceService;
import com.crypto.api.service.support.PaperTradingRealtimeFeedSource;
import com.crypto.api.service.support.PaperTradingSnapshot;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 模拟盘后端自动喂数调度器 —— 幂等 / 限流 / 降级 / KPI 契约。
 * 验证无人值守自动喂数的幂等与失败隔离契约。
 */
@DisplayName("PaperTradingAutoFeedScheduler")
@ExtendWith(MockitoExtension.class)
class PaperTradingAutoFeedSchedulerTest {

    @Mock
    private PaperTradingPersistenceService persistenceService;
    @Mock
    private PaperTradingRealtimeFeedSource realtimeFeedSource;
    @Mock
    private KpiEventService kpiEventService;
    @Mock
    private ScheduledJobCoordinator coordinator;

    private PaperTradingAutoFeedProperties properties;
    private SimpleMeterRegistry meterRegistry;
    private PaperTradingAutoFeedScheduler scheduler;

    @BeforeEach
    void setUp() {
        properties = new PaperTradingAutoFeedProperties();
        meterRegistry = new SimpleMeterRegistry();
        scheduler = new PaperTradingAutoFeedScheduler(
                persistenceService, realtimeFeedSource, kpiEventService,
                properties, coordinator, meterRegistry);
    }

    @Test
    @DisplayName("调度入口必须经 ScheduledJobCoordinator 加锁执行")
    void runAutoFeed_shouldGoThroughCoordinator() {
        scheduler.runAutoFeed();

        verify(coordinator).run(eq("paper-trading-auto-feed"), any(Runnable.class));
    }

    @Test
    @DisplayName("enabled=false 时零动作")
    void internal_shouldDoNothingWhenDisabled() {
        properties.setEnabled(false);

        scheduler.runAutoFeedInternal();

        verifyNoInteractions(persistenceService, realtimeFeedSource, kpiEventService);
    }

    @Test
    @DisplayName("候选枚举必须携带单轮上限（速率限制）")
    void internal_shouldPassMaxAccountsPerCycleAsLimit() {
        properties.setMaxAccountsPerCycle(3);
        when(persistenceService.listRealtimeFeedCandidates(3)).thenReturn(List.of());

        scheduler.runAutoFeedInternal();

        verify(persistenceService).listRealtimeFeedCandidates(3);
    }

    @Test
    @DisplayName("幂等：bar 时间戳未推进时不喂数、不保存、不写 KPI")
    void internal_shouldSkipWhenBarNotNewerThanLastFed() {
        PaperTradingEngine engine = engineWithLastBar("acc-idem", 2_000L);
        when(persistenceService.listRealtimeFeedCandidates(anyInt())).thenReturn(List.of("acc-idem"));
        when(persistenceService.loadEngineSystemForUpdate("acc-idem")).thenReturn(engine);
        when(realtimeFeedSource.latestBar(anyString(), anyString(), isNull(), anyString(), any()))
                .thenReturn(realtimeKlineBar(2_000L));

        scheduler.runAutoFeedInternal();

        verify(persistenceService, never()).saveSnapshotSystem(any());
        verifyNoInteractions(kpiEventService);
        assertThat(meterRegistry.counter("paper_trading.auto_feed.account", "outcome", "skipped_no_new_bar").count())
                .isEqualTo(1.0);
    }

    @Test
    @DisplayName("无人值守只接受 REALTIME_KLINE：FUSED_TICKER 回退 bar 被拒喂")
    void internal_shouldRejectFusedTickerFallbackBars() {
        PaperTradingEngine engine = engineWithLastBar("acc-tick", 2_000L);
        when(persistenceService.listRealtimeFeedCandidates(anyInt())).thenReturn(List.of("acc-tick"));
        when(persistenceService.loadEngineSystemForUpdate("acc-tick")).thenReturn(engine);
        PaperTradingBarRequest tickerBar = realtimeKlineBar(9_000L);
        tickerBar.setDataSource("FUSED_TICKER");
        when(realtimeFeedSource.latestBar(anyString(), anyString(), isNull(), anyString(), any()))
                .thenReturn(tickerBar);

        scheduler.runAutoFeedInternal();

        verify(persistenceService, never()).saveSnapshotSystem(any());
        verifyNoInteractions(kpiEventService);
        assertThat(meterRegistry.counter("paper_trading.auto_feed.account", "outcome", "skipped_no_kline").count())
                .isEqualTo(1.0);
    }

    @Test
    @DisplayName("新 bar 喂数成功：保存快照并写出与前端同构的 KPI 事件")
    void internal_shouldFeedNewBarAndRecordContractCompliantKpiEvent() {
        PaperTradingEngine engine = engineWithLastBar("acc-feed", 2_000L);
        when(persistenceService.listRealtimeFeedCandidates(anyInt())).thenReturn(List.of("acc-feed"));
        when(persistenceService.loadEngineSystemForUpdate("acc-feed")).thenReturn(engine);
        when(realtimeFeedSource.latestBar(eq("BTC-USDT"), eq("1m"), isNull(), eq("MANUAL"), any()))
                .thenReturn(realtimeKlineBar(3_000L));

        scheduler.runAutoFeedInternal();

        verify(persistenceService).saveSnapshotSystem(any(PaperTradingSnapshot.class));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> extraCaptor = ArgumentCaptor.forClass(Map.class);
        verify(kpiEventService).recordEvent(
                eq("paper_trading_signal"), isNull(), eq("BTC-USDT"), anyLong(), anyLong(),
                extraCaptor.capture());
        Map<String, Object> extra = extraCaptor.getValue();

        assertThat(extra)
                .as("extra 必须覆盖 /api/cognition/kpi SQL 消费的全部键")
                .containsEntry("feedMode", "REALTIME")
                .containsEntry("accountId", "acc-feed")
                .containsEntry("signal", "HOLD")
                .containsEntry("interval", "1m")
                .containsEntry("advisoryOnly", true)
                .containsEntry("trigger", "AUTO_FEED_SCHEDULER")
                .containsEntry("decisionTriggerTimestamp", 3_000L)
                .containsKeys("source", "signalSource", "dataSource", "dataFreshnessMs",
                        "lastBarTimestamp", "strategyType",
                        "resultTotalReturnPct", "resultMaxDrawdownPct", "resultWinRatePct",
                        "resultTotalTrades", "resultFinalCapital");
        assertThat((String) extra.get("decisionTraceId"))
                .as("traceId 必须与前端 buildPaperTradingDecisionTraceId 同构")
                .isEqualTo("paper:acc-feed:BTC-USDT:1m:3000:SYSTEM:HOLD");
        assertThat(meterRegistry.counter("paper_trading.auto_feed.account", "outcome", "fed").count())
                .isEqualTo(1.0);
    }

    @Test
    @DisplayName("单账户失败不中断本轮：后续账户仍被处理")
    void internal_shouldIsolatePerAccountFailures() {
        when(persistenceService.listRealtimeFeedCandidates(anyInt()))
                .thenReturn(List.of("acc-bad", "acc-good"));
        when(persistenceService.loadEngineSystemForUpdate("acc-bad"))
                .thenThrow(new IllegalStateException("corrupted state"));
        PaperTradingEngine good = engineWithLastBar("acc-good", 2_000L);
        when(persistenceService.loadEngineSystemForUpdate("acc-good")).thenReturn(good);
        when(realtimeFeedSource.latestBar(anyString(), anyString(), isNull(), anyString(), any()))
                .thenReturn(realtimeKlineBar(3_000L));

        scheduler.runAutoFeedInternal();

        verify(persistenceService).saveSnapshotSystem(any(PaperTradingSnapshot.class));
        assertThat(meterRegistry.counter("paper_trading.auto_feed.account", "outcome", "failed").count())
                .isEqualTo(1.0);
        assertThat(meterRegistry.counter("paper_trading.auto_feed.account", "outcome", "fed").count())
                .isEqualTo(1.0);
    }

    private PaperTradingEngine engineWithLastBar(String accountId, long lastBarTimestamp) {
        PaperTradingEngine engine = PaperTradingEngine.start(accountId, "BTC-USDT", "MANUAL",
                BacktestParams.builder()
                        .symbol("BTC-USDT")
                        .strategyType("MANUAL")
                        .interval("1m")
                        .startTime(1_000L)
                        .endTime(2_000L)
                        .initialCash(new BigDecimal("10000"))
                        .feeRate(BigDecimal.ZERO)
                        .slippageBps(0)
                        .positionSize(BigDecimal.ONE)
                        .build());
        engine.onBar(realtimeKlineBar(lastBarTimestamp));
        return engine;
    }

    private PaperTradingBarRequest realtimeKlineBar(long timestamp) {
        return PaperTradingBarRequest.builder()
                .timestamp(timestamp)
                .open(new BigDecimal("100"))
                .close(new BigDecimal("101"))
                .signal("HOLD")
                .signalLabel("SYSTEM HOLD")
                .feedMode("REALTIME")
                .interval("1m")
                .signalSource("SYSTEM")
                .dataSource("REALTIME_KLINE")
                .dataFreshnessMs(500L)
                .build();
    }
}
