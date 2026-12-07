package com.crypto.api.service;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.PaperTradingBarRequest;
import com.crypto.api.dto.PaperTradingRealtimeFeedRequest;
import com.crypto.api.service.support.BacktestRunPersistenceService;
import com.crypto.api.service.support.PaperTradingEngine;
import com.crypto.api.service.support.PaperTradingPersistenceService;
import com.crypto.api.service.support.PaperTradingFeedService;
import com.crypto.api.service.support.PaperTradingFeedPlanner;
import com.crypto.api.service.support.PaperTradingFeedPlan;
import com.crypto.api.service.support.PaperTradingFeedProgress;
import com.crypto.api.service.support.PaperTradingSnapshot;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("PaperTradingService")
@ExtendWith(MockitoExtension.class)
class PaperTradingServiceTest {

    @Mock
    private PaperTradingPersistenceService persistenceService;

    @Mock
    private PaperTradingFeedService realtimeFeedSource;

    @Mock
    private BacktestRunPersistenceService backtestRunPersistenceService;

    @Test
    @DisplayName("实时 feed 从只读行情源构造 Bar，并只保存 advisory 模拟快照")
    void feedRealtime_shouldUseReadOnlyFeedSourceAndPersistAdvisorySnapshot() {
        PaperTradingEngine engine = PaperTradingEngine.start(
                "paper-realtime", "BTC-USDT", "MACD", params());
        when(persistenceService.loadSnapshot("paper-realtime")).thenReturn(engine.snapshot());
        PaperTradingFeedPlanner planner = org.mockito.Mockito.mock(PaperTradingFeedPlanner.class);
        var bar = PaperTradingBarRequest.builder()
                        .timestamp(1_000L)
                        .open(new BigDecimal("100"))
                        .close(new BigDecimal("101"))
                        .signal("BUY")
                        .signalLabel("MACD BUY")
                        .feedMode("REALTIME")
                        .interval("1m")
                        .signalSource("STRATEGY")
                        .dataSource("REALTIME_KLINE")
                        .dataFreshnessMs(250L)
                        .build();
        when(planner.plan(any(), any())).thenReturn(new PaperTradingFeedPlan(
                java.util.List.of(new PaperTradingFeedPlan.Bar(bar, false)),
                new PaperTradingFeedProgress(PaperTradingFeedProgress.Status.CURRENT, null, 2_000L, 1_000L,
                        61_000L, 1, 0, 0, null, null, null)));
        var prepared = new PaperTradingPersistenceService.PreparedFeed(
                com.crypto.api.entity.PaperTradingPosition.builder()
                        .updatedAt(com.crypto.common.utils.DateTimeUtil.timestampToUtcDateTime(2_000L)).build(),
                java.util.List.of(), null, 0);
        when(persistenceService.prepareFeed(org.mockito.ArgumentMatchers.isNull(), eq(0), any())).thenReturn(prepared);

        PaperTradingService service = new PaperTradingService(
                persistenceService, new PaperTradingFeedService(persistenceService, planner), backtestRunPersistenceService);
        PaperTradingSnapshot snapshot = service.feedRealtime(
                "paper-realtime",
                PaperTradingRealtimeFeedRequest.builder().interval("1m").build());

        assertThat(snapshot.isAdvisoryOnly()).isTrue();
        assertThat(snapshot.getFeedMode()).isEqualTo("REALTIME");
        assertThat(snapshot.getSignalSource()).isEqualTo("STRATEGY");
        assertThat(snapshot.getSignal()).isEqualTo("BUY");
        assertThat(snapshot.getDataSource()).isEqualTo("REALTIME_KLINE");
        assertThat(snapshot.getDataFreshnessMs()).isEqualTo(250L);
        assertThat(snapshot.getLastBarTimestamp()).isEqualTo(1_000L);
        assertThat(snapshot.getUpdatedAt()).isEqualTo(2_000L);

        ArgumentCaptor<PaperTradingSnapshot> snapshotCaptor = ArgumentCaptor.forClass(PaperTradingSnapshot.class);
        verify(persistenceService).prepareFeed(org.mockito.ArgumentMatchers.isNull(), eq(0), snapshotCaptor.capture());
        verify(persistenceService).commitFeed(prepared);
        assertThat(snapshotCaptor.getValue()).isSameAs(snapshot);
    }

    @Test
    @DisplayName("从受权持久化回测复制参数创建实时模拟账户，不注入历史成交")
    void startFromBacktestRun_shouldUsePersistedSourceAndKeepRealtimeStateEmpty() {
        BacktestParams sourceParams = params();
        sourceParams.setStrategyParams(java.util.Map.of("fastPeriod", 12));
        when(backtestRunPersistenceService.loadAccessibleSuccessfulSource("a".repeat(32)))
                .thenReturn(new BacktestRunPersistenceService.BacktestRunSource(
                        "a".repeat(32), sourceParams, "canonical-v1", "build-123"));

        PaperTradingService service = new PaperTradingService(
                persistenceService, realtimeFeedSource, backtestRunPersistenceService);
        PaperTradingSnapshot snapshot = service.startFromBacktestRun("a".repeat(32));

        assertThat(snapshot.isAdvisoryOnly()).isTrue();
        assertThat(snapshot.getFeedMode()).isEqualTo("REALTIME");
        assertThat(snapshot.getLastBarTimestamp()).isNull();
        assertThat(snapshot.getResult().getTrades()).isEmpty();
        assertThat(snapshot.getSourceBacktestRunId()).isEqualTo("a".repeat(32));
        assertThat(snapshot.getSourceDataVersion()).isEqualTo("canonical-v1");
        assertThat(snapshot.getSourceCodeVersion()).isEqualTo("build-123");
        assertThat(snapshot.getParams().getStartTime()).isEqualTo(snapshot.getParams().getEndTime());
        verify(persistenceService).saveSnapshot(snapshot);
    }

    @Test
    @DisplayName("来源回测不可访问或未成功持久化时拒绝创建模拟盘")
    void startFromBacktestRun_shouldRejectUnavailableSource() {
        when(backtestRunPersistenceService.loadAccessibleSuccessfulSource("d".repeat(32))).thenReturn(null);

        PaperTradingService service = new PaperTradingService(
                persistenceService, realtimeFeedSource, backtestRunPersistenceService);

        assertThatThrownBy(() -> service.startFromBacktestRun("d".repeat(32)))
                .isInstanceOf(com.crypto.api.exception.BusinessException.class)
                .hasMessage("persisted backtest run not found or inaccessible");
        verify(persistenceService, never()).saveSnapshot(any());
    }

    @Test
    @DisplayName("来源账户并发创建命中唯一约束时复用已持久化账户")
    void startFromBacktestRun_shouldReuseAccountAfterDuplicateKeyRace() {
        String runId = "c".repeat(32);
        BacktestParams sourceParams = params();
        PaperTradingSnapshot existing = PaperTradingSnapshot.builder()
                .accountId("paper-concurrent")
                .sourceBacktestRunId(runId)
                .build();
        when(backtestRunPersistenceService.loadAccessibleSuccessfulSource(runId))
                .thenReturn(new BacktestRunPersistenceService.BacktestRunSource(
                        runId, sourceParams, "canonical-v1", "build-123"));
        when(persistenceService.findAccessibleSnapshotBySourceRun(runId))
                .thenReturn(null, existing);
        doThrow(new org.springframework.dao.DuplicateKeyException("duplicate source run"))
                .when(persistenceService).saveSnapshot(any(PaperTradingSnapshot.class));

        PaperTradingService service = new PaperTradingService(
                persistenceService, realtimeFeedSource, backtestRunPersistenceService);

        assertThat(service.startFromBacktestRun(runId)).isSameAs(existing);
        verify(persistenceService).saveSnapshot(any(PaperTradingSnapshot.class));
        verify(persistenceService, org.mockito.Mockito.times(2)).findAccessibleSnapshotBySourceRun(runId);
    }

    @Test
    @DisplayName("同一回测来源已有账户时复用快照，不重新读取或写入")
    void startFromBacktestRun_shouldReuseExistingSourceAccount() {
        PaperTradingSnapshot existing = PaperTradingSnapshot.builder().accountId("paper-existing").build();
        when(persistenceService.findAccessibleSnapshotBySourceRun("b".repeat(32))).thenReturn(existing);

        PaperTradingService service = new PaperTradingService(
                persistenceService, realtimeFeedSource, backtestRunPersistenceService);

        assertThat(service.startFromBacktestRun("b".repeat(32))).isSameAs(existing);
        verify(backtestRunPersistenceService, never()).loadAccessibleSuccessfulSource(any());
        verify(persistenceService, never()).saveSnapshot(any());
    }

    @Test
    @DisplayName("续建时保留既有回测账户的冲突响应，不再查找回测来源")
    void startFromBacktestRun_deletedAccountIsConflict() {
        when(persistenceService.findAccessibleSnapshotBySourceRun("run-1")).thenThrow(
                new com.crypto.api.exception.BusinessException(com.crypto.api.exception.BizCode.RESOURCE_CONFLICT,
                        "the paper trading account created from this backtest run was deleted"));
        PaperTradingService service = new PaperTradingService(
                persistenceService, realtimeFeedSource, backtestRunPersistenceService);

        assertThatThrownBy(() -> service.startFromBacktestRun("run-1"))
                .isInstanceOf(com.crypto.api.exception.BusinessException.class)
                .extracting(ex -> ((com.crypto.api.exception.BusinessException) ex).getHttpStatus().value())
                .isEqualTo(409);
        verify(backtestRunPersistenceService, never()).loadAccessibleSuccessfulSource(any());
    }

    @Test
    @DisplayName("FR-17 从回测再建账户时，已停止的账户照常交回（停止不等于删除）")
    void startFromBacktestRun_stoppedAccountIsReturned() {
        PaperTradingSnapshot stopped = PaperTradingSnapshot.builder()
                .accountId("paper-stopped").status("STOPPED").build();
        when(persistenceService.findAccessibleSnapshotBySourceRun("run-2")).thenReturn(stopped);
        PaperTradingService service = new PaperTradingService(
                persistenceService, realtimeFeedSource, backtestRunPersistenceService);

        assertThat(service.startFromBacktestRun("run-2")).isSameAs(stopped);
    }

    @Test
    @DisplayName("FR-17 停止与删除走持久层的加锁状态变更")
    void stopAndDelete_changeStatus() {
        PaperTradingSnapshot stopped = PaperTradingSnapshot.builder().accountId("a").status("STOPPED").build();
        when(persistenceService.stopAccount("a")).thenReturn(stopped);
        PaperTradingService service = new PaperTradingService(
                persistenceService, realtimeFeedSource, backtestRunPersistenceService);

        assertThat(service.stop("a")).isSameAs(stopped);
        service.delete("a");
        verify(persistenceService).deleteAccount("a");
    }

    @Test
    @DisplayName("FR-18 新建账户只接受 MANUAL 与引擎能计算的策略，其余 400")
    void start_rejectsStrategiesTheEngineCannotRun() {
        PaperTradingService service = new PaperTradingService(
                persistenceService, realtimeFeedSource, backtestRunPersistenceService);
        when(realtimeFeedSource.supportsStrategy("FOO")).thenReturn(false);

        assertThatThrownBy(() -> service.start(com.crypto.api.dto.PaperTradingStartRequest.builder()
                        .symbol("BTC-USDT").strategyType("foo").initialCash(new BigDecimal("1000")).build()))
                .isInstanceOf(com.crypto.api.exception.BusinessException.class)
                .extracting(ex -> ((com.crypto.api.exception.BusinessException) ex).getHttpStatus().value())
                .isEqualTo(400);
        verify(persistenceService, never()).saveSnapshot(any());
    }

    @Test
    @DisplayName("FR-18 新建策略账户：类型归一为大写")
    void start_acceptsRegisteredStrategy() {
        PaperTradingService service = new PaperTradingService(
                persistenceService, realtimeFeedSource, backtestRunPersistenceService);
        when(realtimeFeedSource.supportsStrategy("MACD")).thenReturn(true);

        PaperTradingSnapshot snapshot = service.start(com.crypto.api.dto.PaperTradingStartRequest.builder()
                .symbol("BTC-USDT").strategyType("macd").initialCash(new BigDecimal("1000")).build());

        assertThat(snapshot.getStrategyType()).isEqualTo("MACD");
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
