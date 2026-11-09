package com.crypto.api.service;

import com.crypto.api.config.PaperTradingAutoFeedProperties;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.dto.PaperTradingBarRequest;
import com.crypto.api.service.support.PaperTradingDecisionTrace;
import com.crypto.api.service.support.PaperTradingEngine;
import com.crypto.api.service.support.PaperTradingPersistenceService;
import com.crypto.api.service.support.PaperTradingRealtimeFeedSource;
import com.crypto.api.service.support.PaperTradingSnapshot;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.utils.DateTimeUtil;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 模拟盘后端自动喂数调度器。
 *
 * <p>把最新完整 1m K 线自动喂给实时模式账户，使 outcome 样本在无人值守期间持续积累。
 * 设计要点：</p>
 * <ul>
 * <li><b>幂等</b>：bar 时间戳未推进（≤ 账户 lastBarTimestamp）则跳过，重复调度不产生重复成交/KPI；</li>
 * <li><b>只接受 REALTIME_KLINE</b>：FUSED_TICKER 回退 bar 的时间戳逐 tick 变化，无人值守下会
 * 击穿幂等并污染 1m 口径，拿不到 K 线就本轮跳过；</li>
 * <li><b>速率限制</b>：单轮账户数由 {@code maxAccountsPerCycle} 截断，候选按 updated_at 升序公平轮转；</li>
 * <li><b>KPI 事件服务端写入</b>：前端不在环，必须由本类写 {@code paper_trading_signal} 事件且与前端
 * 同构（键集与 decisionTraceId 格式），否则样本进不了决策质量事实表；</li>
 * <li><b>只建议不执行</b>：本类只推进模拟账户，不触碰真实交易、参数或通知。</li>
 * </ul>
 */
@Slf4j
@Service
public class PaperTradingAutoFeedScheduler {

    static final String JOB_NAME = "paper-trading-auto-feed";

    private static final String OUTCOME_FED = "fed";
    private static final String OUTCOME_SKIPPED_NO_NEW_BAR = "skipped_no_new_bar";
    private static final String OUTCOME_SKIPPED_NO_KLINE = "skipped_no_kline";
    private static final String OUTCOME_FAILED = "failed";

    private final PaperTradingPersistenceService persistenceService;
    private final PaperTradingRealtimeFeedSource realtimeFeedSource;
    private final KpiEventService kpiEventService;
    private final PaperTradingAutoFeedProperties properties;
    private final ScheduledJobCoordinator coordinator;
    private final MeterRegistry meterRegistry;
    private final TransactionTemplate transactionTemplate;

    @Autowired
    public PaperTradingAutoFeedScheduler(PaperTradingPersistenceService persistenceService,
            PaperTradingRealtimeFeedSource realtimeFeedSource,
            KpiEventService kpiEventService,
            PaperTradingAutoFeedProperties properties,
            ScheduledJobCoordinator coordinator,
            MeterRegistry meterRegistry,
            PlatformTransactionManager transactionManager) {
        this.persistenceService = persistenceService;
        this.realtimeFeedSource = realtimeFeedSource;
        this.kpiEventService = kpiEventService;
        this.properties = properties;
        this.coordinator = coordinator;
        this.meterRegistry = meterRegistry;
        this.transactionTemplate = transactionManager == null ? null : new TransactionTemplate(transactionManager);
    }

    PaperTradingAutoFeedScheduler(PaperTradingPersistenceService persistenceService,
            PaperTradingRealtimeFeedSource realtimeFeedSource,
            KpiEventService kpiEventService,
            PaperTradingAutoFeedProperties properties,
            ScheduledJobCoordinator coordinator,
            MeterRegistry meterRegistry) {
        this(persistenceService, realtimeFeedSource, kpiEventService, properties,
                coordinator, meterRegistry, null);
    }

    @Scheduled(fixedDelayString = "${crypto.paper-trading.auto-feed.intervalMs:60000}")
    public void runAutoFeed() {
        coordinator.run(JOB_NAME, this::runAutoFeedInternal);
    }

    void runAutoFeedInternal() {
        if (!properties.isEnabled()) {
            return;
        }
        List<String> accountIds = persistenceService.listRealtimeFeedCandidates(properties.getMaxAccountsPerCycle());
        if (accountIds == null || accountIds.isEmpty()) {
            return;
        }
        for (String accountId : accountIds) {
            try {
                feedAccount(accountId);
            } catch (Exception ex) {
                recordOutcome(OUTCOME_FAILED);
                log.warn("Paper trading auto feed failed: accountId={}, reason={}",
                        accountId, ex.getClass().getSimpleName());
            }
        }
    }

    void feedAccount(String accountId) {
        if (transactionTemplate == null) {
            feedAccountLocked(accountId);
            return;
        }
        transactionTemplate.executeWithoutResult(status -> feedAccountLocked(accountId));
    }

    private void feedAccountLocked(String accountId) {
        long startedAtMs = DateTimeUtil.nowUtcInstant().toEpochMilli();
        PaperTradingEngine engine = persistenceService.loadEngineSystemForUpdate(accountId);
        String interval = resolveInterval(engine);
        PaperTradingBarRequest bar = realtimeFeedSource.latestBar(
                engine.getSymbol(), interval, null, engine.getStrategyType(), engine.getParams());

        if (!"REALTIME_KLINE".equals(bar.getDataSource())) {
            recordOutcome(OUTCOME_SKIPPED_NO_KLINE);
            return;
        }
        Long lastFedTimestamp = engine.snapshot().getLastBarTimestamp();
        if (lastFedTimestamp != null && bar.getTimestamp() != null && bar.getTimestamp() <= lastFedTimestamp) {
            recordOutcome(OUTCOME_SKIPPED_NO_NEW_BAR);
            return;
        }

        PaperTradingSnapshot snapshot = engine.onBar(bar);
        persistenceService.saveSnapshotSystem(snapshot);
        recordKpiEvent(snapshot, startedAtMs);
        recordOutcome(OUTCOME_FED);
    }

    /**
     * 服务端写 paper_trading_signal KPI 事件。
     * extra 键集与前端 PaperTradingWorkspace.vue 同构（/api/cognition/kpi 与
     * ads_decision_trace_event 按这些键消费）；trigger 为增量键，标记调度来源。
     */
    private void recordKpiEvent(PaperTradingSnapshot snapshot, long startedAtMs) {
        long nowMs = DateTimeUtil.nowUtcInstant().toEpochMilli();
        BacktestResult result = snapshot.getResult();

        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("source", "paper-trading");
        extra.put("trigger", "AUTO_FEED_SCHEDULER");
        extra.put("accountId", snapshot.getAccountId());
        extra.put("feedMode", snapshot.getFeedMode());
        extra.put("signal", snapshot.getSignal());
        extra.put("signalSource", snapshot.getSignalSource());
        extra.put("dataSource", snapshot.getDataSource());
        extra.put("dataFreshnessMs", snapshot.getDataFreshnessMs());
        extra.put("interval", snapshot.getInterval());
        extra.put("advisoryOnly", snapshot.isAdvisoryOnly());
        extra.put("lastBarTimestamp", snapshot.getLastBarTimestamp());
        extra.put("decisionTraceId", PaperTradingDecisionTrace.buildTraceId(
                snapshot.getAccountId(),
                snapshot.getSymbol(),
                snapshot.getInterval(),
                snapshot.getLastBarTimestamp(),
                normalizeSignalSource(snapshot.getSignalSource()),
                snapshot.getSignal()));
        extra.put("decisionTriggerTimestamp", snapshot.getLastBarTimestamp());
        extra.put("strategyType", snapshot.getStrategyType());
        extra.put("resultTotalReturnPct", result == null ? null : result.getTotalReturn());
        extra.put("resultMaxDrawdownPct", result == null ? null : result.getMaxDrawdown());
        extra.put("resultWinRatePct", result == null ? null : result.getWinRate());
        extra.put("resultTotalTrades", result == null ? null : result.getTotalTrades());
        extra.put("resultFinalCapital", result == null ? null : result.getFinalCapital());

        kpiEventService.recordEvent(
                "paper_trading_signal",
                null,
                snapshot.getSymbol(),
                Math.max(0L, nowMs - startedAtMs),
                nowMs,
                extra);
    }

    private String resolveInterval(PaperTradingEngine engine) {
        String interval = engine.getParams() == null ? null : engine.getParams().getInterval();
        return interval == null || interval.isBlank() ? "1m" : interval.trim().toLowerCase(Locale.ROOT);
    }

    private String normalizeSignalSource(String signalSource) {
        return signalSource == null || signalSource.isBlank() ? "SYSTEM" : signalSource;
    }

    private void recordOutcome(String outcome) {
        meterRegistry.counter("paper_trading.auto_feed.account", "outcome", outcome).increment();
    }
}
