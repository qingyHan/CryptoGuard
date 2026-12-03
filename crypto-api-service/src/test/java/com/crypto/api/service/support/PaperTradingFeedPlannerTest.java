package com.crypto.api.service.support;

import com.crypto.api.config.PaperTradingFeedProperties;
import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.MarketDataDTO;
import com.crypto.api.dto.PaperTradingRealtimeFeedRequest;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.port.outbound.MarketDataQueryPort;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.repository.QuoteReferenceRepository;
import com.crypto.api.service.impl.MarketDataServiceImpl;
import com.crypto.api.service.strategy.MacdStrategy;
import com.crypto.api.service.strategy.StrategyLatestSignalParityTest;
import com.crypto.api.service.strategy.TradingStrategyRegistry;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.entity.KlineData;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.IntStream;

import static com.crypto.api.service.support.PaperTradingFeedProgress.Reason;
import static com.crypto.api.service.support.PaperTradingFeedProgress.Status;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PaperTradingFeedPlannerTest {
    private static final long START = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli();
    private final MarketDataQueryPort market = mock(MarketDataQueryPort.class);
    private final TradingStrategyRegistry strategies = StrategyLatestSignalParityTest.registry();
    private final PaperTradingFeedProperties properties = new PaperTradingFeedProperties();

    @Test
    void catchesUpChronologicallyWithoutReplayingTodaysManualInstructionIntoHistory() {
        answer(1, 2, 3, 4);
        var plan = planner(5).plan(base(0L), PaperTradingRealtimeFeedRequest.builder().signal("BUY").build());
        assertThat(plan.bars()).extracting(bar -> bar.input().getTimestamp())
                .containsExactly(at(1), at(2), at(3), at(4));
        assertThat(plan.bars()).extracting(bar -> bar.input().getSignal()).containsExactly("HOLD", "HOLD", "HOLD", "BUY");
        assertThat(plan.bars()).extracting(bar -> bar.input().getSignalSource()).containsExactly("SYSTEM", "SYSTEM", "SYSTEM", "MANUAL");
        assertThat(plan.bars()).extracting(PaperTradingFeedPlan.Bar::recovery).containsExactly(true, true, true, false);
        assertThat(plan.progress().status()).isEqualTo(Status.CURRENT);
        assertThat(plan.progress().recoveredBars()).isEqualTo(3);
        assertThat(plan.progress().nextBarTimestamp()).isEqualTo(at(5));
    }

    @Test
    void anAutomaticManualAccountAdvanceIsASystemHoldWithoutAnInventedManualInstruction() {
        answer(4);
        var plan = planner(5).plan(base(3L), null);
        assertThat(plan.bars()).singleElement().satisfies(bar -> {
            assertThat(bar.recovery()).isFalse();
            assertThat(bar.input().getSignal()).isEqualTo("HOLD");
            assertThat(bar.input().getSignalSource()).isEqualTo("SYSTEM");
            assertThat(bar.input().getSignalLabel()).isEqualTo("SYSTEM HOLD");
        });
    }

    @Test
    void missingMiddleBarStopsAtTheFirstGapAndDoesNotDiscardItsPrecedingContinuousInput() {
        answer(1, 3, 4);
        var plan = planner(5).plan(base(0L), null);
        assertThat(plan.bars()).extracting(bar -> bar.input().getTimestamp()).containsExactly(at(1));
        assertThat(plan.progress().status()).isEqualTo(Status.GAP);
        assertThat(plan.progress().reason()).isEqualTo(Reason.MISSING_BAR);
        assertThat(plan.progress().nextBarTimestamp()).isEqualTo(at(2));
    }

    @Test
    void configuredBatchSizeKeepsAnExplicitRecoveryCursor() {
        properties.setMaxBarsPerBatch(2);
        answer(1, 2, 3, 4);
        var plan = planner(5).plan(base(0L), null);
        assertThat(plan.bars()).hasSize(2);
        assertThat(plan.progress().status()).isEqualTo(Status.RECOVERING);
        assertThat(plan.progress().nextBarTimestamp()).isEqualTo(at(3));
        var query = ArgumentCaptor.forClass(MarketDataDTO.KlineQueryRequest.class);
        verify(market).getKlineData(query.capture());
        assertThat(query.getValue().getEndTime()).isEqualTo(DateTimeUtil.timestampToUtcDateTime(at(3) - 1));
        assertThat(query.getValue().getLimit()).isEqualTo(2);
    }

    @Test
    void nextBatchRetainsTheRecoveryHistoryAfterCatchingUp() {
        answer(3, 4);
        var base = base(2L);
        base.setFeedProgress(new PaperTradingFeedProgress(Status.RECOVERING, null, at(5), at(4), at(3),
                2, 2, 2, at(5), at(1), at(2)));
        var plan = planner(5).plan(base, null);
        assertThat(plan.progress().status()).isEqualTo(Status.CURRENT);
        assertThat(plan.progress().totalRecoveredBars()).isEqualTo(3);
        assertThat(plan.progress().lastRecoveryFrom()).isEqualTo(at(3));
        assertThat(plan.progress().lastRecoveryTo()).isEqualTo(at(3));
    }

    @Test
    void aFormingThirtyMinuteBucketIsNotAnExecutionBarEvenIfTheMarketReturnsIt() {
        var base = base(null);
        base.setInterval("30m");
        base.getParams().setInterval("30m");
        answer(0);
        var before = plannerAt(at(30) - 1).plan(base, null);
        assertThat(before.bars()).isEmpty();
        assertThat(before.progress().reason()).isEqualTo(Reason.NO_CLOSED_BAR);
        var closed = plannerAt(at(30)).plan(base, null);
        assertThat(closed.bars()).extracting(bar -> bar.input().getTimestamp()).containsExactly(at(0));
        assertThat(closed.bars().get(0).recovery()).isFalse();
    }

    @Test
    void explicitDifferentIntervalIsRejectedBeforeReadingTheMarket() {
        assertThatThrownBy(() -> planner(5).plan(base(0L),
                PaperTradingRealtimeFeedRequest.builder().interval("30m").build()))
                .isInstanceOf(BusinessException.class).hasMessageContaining("match the account");
        verifyNoInteractions(market);
    }

    @Test
    void legacyConflictingOrMisalignedProgressDoesNotGetSilentlyReinterpreted() {
        var base = base(0L);
        base.setInterval("30m");
        assertThat(planner(5).plan(base, null).progress().reason()).isEqualTo(Reason.ACCOUNT_INTERVAL_MISMATCH);
        base.setInterval("1m");
        base.setLastBarTimestamp(at(0) + 1);
        assertThat(planner(5).plan(base, null).progress().reason()).isEqualTo(Reason.CURSOR_MISALIGNED);
        verifyNoInteractions(market);
    }

    @Test
    void anAlreadyConsumedClosedBarDoesNotReadOrCreateAnotherInput() {
        var plan = planner(5).plan(base(4L), null);
        assertThat(plan.bars()).isEmpty();
        assertThat(plan.progress().status()).isEqualTo(Status.CURRENT);
        assertThat(plan.progress().reason()).isEqualTo(Reason.NO_NEW_BAR);
        verifyNoInteractions(market);
    }

    @Test
    void aClosedAggregatedBarUsesItsWholeMinuteBucketThroughTheActualMarketService() {
        var repository = mock(ClickHouseRepository.class);
        var minutes = IntStream.rangeClosed(30, 60).mapToObj(minute -> KlineData.builder()
                .symbol("BTC-USDT").interval("1m")
                .openTime(DateTimeUtil.timestampToUtcDateTime(at(minute)))
                .closeTime(DateTimeUtil.timestampToUtcDateTime(at(minute + 1)))
                .open(BigDecimal.valueOf(70 + minute)).close(BigDecimal.valueOf(71 + minute))
                .high(BigDecimal.valueOf(72 + minute)).low(BigDecimal.valueOf(69 + minute))
                .volume(BigDecimal.ONE).quoteVolume(BigDecimal.valueOf(71 + minute)).trades(1).build()).toList();
        when(repository.queryCanonicalKlineData(eq("BTC-USDT"), eq("1m"), any(), any(), anyInt()))
                .thenAnswer(invocation -> {
                    java.time.LocalDateTime start = invocation.getArgument(2);
                    java.time.LocalDateTime end = invocation.getArgument(3);
                    // 仓储替身执行实际 SQL 的时间上下界；聚合、转换和恢复规划均走生产实现。
                    return minutes.stream().filter(row -> !row.getOpenTime().isBefore(start)
                            && !row.getOpenTime().isAfter(end)).toList();
                });
        var base = base(0L);
        base.setInterval("30m");
        base.getParams().setInterval("30m");
        var meters = new SimpleMeterRegistry();
        try {
            var actualMarket = new MarketDataServiceImpl(repository, null, null, null,
                    new KlineAggregationService(repository), new ObjectMapper(), meters,
                    mock(QuoteReferenceRepository.class));
            var planner = new PaperTradingFeedPlanner(actualMarket, strategies, properties,
                    Clock.fixed(Instant.ofEpochMilli(at(60)), ZoneOffset.UTC));
            var plan = planner.plan(base, null);

            assertThat(plan.bars()).singleElement().satisfies(bar -> {
                assertThat(bar.input().getTimestamp()).isEqualTo(at(30));
                assertThat(bar.input().getOpen()).isEqualByComparingTo("100");
                assertThat(bar.input().getClose()).isEqualByComparingTo("130");
            });
            assertThat(plan.progress().status()).isEqualTo(Status.CURRENT);
        } finally {
            meters.close();
        }
    }

    @Test
    void aQuoteCannotFillTheAbsenceOfAClosedExecutionBar() {
        answer();
        var plan = planner(5).plan(base(null), null);
        assertThat(plan.bars()).isEmpty();
        assertThat(plan.progress().status()).isEqualTo(Status.WAITING);
        verify(market, never()).getCurrentQuote(anyString(), anyString());
    }

    @Test
    void missingStrategyWarmupIsExplicitAndDoesNotExecuteAnOldPendingSignal() {
        var base = base(1L);
        base.setStrategyType("MACD");
        base.getParams().setStrategyType("MACD");
        answer(0, 1, 2, 3, 4);
        var plan = planner(5).plan(base, null);
        assertThat(plan.bars()).isEmpty();
        assertThat(plan.progress().reason()).isEqualTo(Reason.INSUFFICIENT_HISTORY);
        assertThat(plan.progress().nextBarTimestamp()).isEqualTo(at(2));
    }

    @Test
    void everyRecoveredStrategySignalUsesOnlyTheHistoryThroughItsOwnBar() {
        var registry = mock(TradingStrategyRegistry.class);
        var strategy = spy(new MacdStrategy());
        when(registry.supports("MACD")).thenReturn(true);
        when(registry.resolve("MACD")).thenReturn(strategy);
        var base = base(40L);
        base.setStrategyType("MACD");
        base.getParams().setStrategyType("MACD");
        answer(IntStream.rangeClosed(0, 60).toArray());
        var planner = new PaperTradingFeedPlanner(market, registry, properties, Clock.fixed(Instant.ofEpochMilli(at(46)), ZoneOffset.UTC));
        var plan = planner.plan(base, null);
        assertThat(plan.bars()).hasSize(5);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<com.crypto.common.entity.KlineData>> seen = ArgumentCaptor.forClass(List.class);
        verify(strategy, times(5)).latestSignal(seen.capture(), same(base.getParams()));
        for (int index = 0; index < plan.bars().size(); index++) {
            long end = plan.bars().get(index).input().getTimestamp();
            assertThat(seen.getAllValues().get(index)).allSatisfy(row ->
                    assertThat(DateTimeUtil.utcDateTimeToTimestamp(row.getOpenTime())).isLessThanOrEqualTo(end));
            assertThat(DateTimeUtil.utcDateTimeToTimestamp(seen.getAllValues().get(index).getLast().getOpenTime()))
                    .isEqualTo(end);
            var expected = new MacdStrategy().latestSignal(seen.getAllValues().get(index), base.getParams());
            assertThat(plan.bars().get(index).input().getSignal()).isEqualTo(expected.signal());
        }
    }

    @Test
    void storageFailureIsNotAnEmptyOrCurrentPlan() {
        when(market.getKlineData(any())).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("synthetic outage"));
        assertThatThrownBy(() -> planner(5).plan(base(0L), null))
                .isInstanceOf(org.springframework.dao.DataAccessResourceFailureException.class);
    }

    @Test
    void legacyUnknownStrategyIsExplicitlyBlocked() {
        var base = base(0L);
        base.setStrategyType("LEGACY");
        assertThat(planner(5).plan(base, null).progress().reason()).isEqualTo(Reason.UNSUPPORTED_STRATEGY);
        verifyNoInteractions(market);
    }

    @Test
    void supportsManualAndRegisteredStrategiesWithoutTreatingUnknownTypesAsManual() {
        assertThat(planner(5).supportsStrategy("manual")).isTrue();
        assertThat(planner(5).supportsStrategy("MACD")).isTrue();
        assertThat(planner(5).supportsStrategy("KDJ")).isTrue();
        assertThat(planner(5).supportsStrategy("LEGACY")).isFalse();
        assertThat(planner(5).supportsStrategy(null)).isFalse();
    }

    @Test
    void strategyAccountIgnoresTheRequestsManualSignal() {
        answer(IntStream.rangeClosed(0, 50).toArray());
        var base = base(null);
        base.setStrategyType("MACD");
        base.getParams().setStrategyType("MACD");
        var plan = planner(51).plan(base, PaperTradingRealtimeFeedRequest.builder().signal("BUY").build());
        assertThat(plan.bars()).hasSize(1);
        assertThat(plan.bars().getFirst().input().getSignal()).isEqualTo("HOLD");
        assertThat(plan.bars().getFirst().input().getSignalSource()).isEqualTo("STRATEGY");
    }

    private PaperTradingFeedPlanner planner(long minute) {
        return plannerAt(at(minute));
    }

    private PaperTradingFeedPlanner plannerAt(long at) {
        return new PaperTradingFeedPlanner(market, strategies, properties, Clock.fixed(Instant.ofEpochMilli(at), ZoneOffset.UTC));
    }

    private static long at(long minute) {
        return START + minute * 60_000L;
    }

    private static PaperTradingSnapshot base(Long lastMinute) {
        var params = BacktestParams.builder().symbol("BTC-USDT").interval("1m").strategyType("MANUAL")
                .initialCash(new BigDecimal("10000")).build();
        return PaperTradingSnapshot.builder().accountId("recovery-account").symbol("BTC-USDT")
                .status("RUNNING").interval("1m").strategyType("MANUAL").params(params)
                .lastBarTimestamp(lastMinute == null ? null : at(lastMinute)).build();
    }

    private void answer(int... minutes) {
        var rows = IntStream.of(minutes).mapToObj(minute -> MarketDataDTO.KlineData.builder()
                .openTime(Instant.ofEpochMilli(at(minute))).open("100").high("102").low("99").close("101")
                .volume("10").build()).toList();
        when(market.getKlineData(any())).thenReturn(MarketDataDTO.KlineResponse.builder().data(rows).count(rows.size()).build());
    }
}
