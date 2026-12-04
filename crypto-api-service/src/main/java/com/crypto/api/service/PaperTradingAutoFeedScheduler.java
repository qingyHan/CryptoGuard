package com.crypto.api.service;

import com.crypto.api.config.PaperTradingAutoFeedProperties;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.service.support.PaperTradingDecisionTrace;
import com.crypto.api.service.support.PaperTradingPersistenceService;
import com.crypto.api.service.support.PaperTradingFeedService;
import com.crypto.api.service.support.PaperTradingFeedProgress;
import com.crypto.api.service.support.PaperTradingSnapshot;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.utils.DateTimeUtil;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 模拟盘后端自动喂数调度器。
 *
 * <p>按账户周期顺序推进已收盘输入，缺口停止，恢复计算与普通推进分开表达。
 * 设计要点：</p>
 * <ul>
 * <li><b>幂等</b>：bar 时间戳未推进（≤ 账户 lastBarTimestamp）则跳过，重复调度不产生重复成交/KPI；</li>
 * <li><b>输入</b>：实时入口共用已收盘的连续 K 线规划，没有输入时记录等待或缺口；</li>
 * <li><b>速率限制</b>：单轮账户数由 {@code maxAccountsPerCycle} 截断，候选按独立的尝试时间轮转；</li>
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
    private static final String OUTCOME_SKIPPED_INACTIVE = "skipped_inactive";
    private static final String OUTCOME_WAITING = "waiting";
    private static final String OUTCOME_GAP = "gap";
    private static final String OUTCOME_RECOVERED = "recovered";
    private static final String OUTCOME_FAILED = "failed";

    private final PaperTradingPersistenceService persistenceService;
    private final PaperTradingFeedService feedService;
    private final KpiEventService kpiEventService;
    private final PaperTradingAutoFeedProperties properties;
    private final ScheduledJobCoordinator coordinator;
    private final MeterRegistry meterRegistry;

    public PaperTradingAutoFeedScheduler(PaperTradingPersistenceService persistenceService,
            PaperTradingFeedService feedService,
            KpiEventService kpiEventService,
            PaperTradingAutoFeedProperties properties,
            ScheduledJobCoordinator coordinator,
            MeterRegistry meterRegistry) {
        this.persistenceService = persistenceService;
        this.feedService = feedService;
        this.kpiEventService = kpiEventService;
        this.properties = properties;
        this.coordinator = coordinator;
        this.meterRegistry = meterRegistry;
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
                if (!persistenceService.recordRealtimeFeedAttempt(accountId)) {
                    recordOutcome(OUTCOME_SKIPPED_INACTIVE);
                    continue;
                }
                feedAccount(accountId);
            } catch (Exception ex) {
                recordOutcome(OUTCOME_FAILED);
                log.warn("Paper trading auto feed failed: accountId={}, reason={}",
                        accountId, ex.getClass().getSimpleName());
            }
        }
    }

    void feedAccount(String accountId) {
        long startedAtMs = DateTimeUtil.nowUtcInstant().toEpochMilli();
        PaperTradingSnapshot snapshot = feedService.feedSystem(accountId);
        PaperTradingFeedProgress progress = snapshot.getFeedProgress();
        if (progress == null) {
            throw new IllegalStateException("Paper trading feed did not return progress");
        }
        meterRegistry.counter("paper_trading.auto_feed.bars", "kind", "processed").increment(progress.processedBars());
        meterRegistry.counter("paper_trading.auto_feed.bars", "kind", "recovered").increment(progress.recoveredBars());
        if (progress.status() == PaperTradingFeedProgress.Status.GAP) {
            recordOutcome(OUTCOME_GAP);
            return;
        }
        if (!Boolean.TRUE.equals(snapshot.getAccepted())) {
            recordOutcome(progress.status() == PaperTradingFeedProgress.Status.WAITING
                    ? OUTCOME_WAITING : OUTCOME_SKIPPED_NO_NEW_BAR);
            return;
        }
        if (progress.recoveredBars() > 0 || progress.status() == PaperTradingFeedProgress.Status.RECOVERING) {
            // 历史补算保留在账户与成交；不能冒充过去在线产生的决策 KPI。
            recordOutcome(OUTCOME_RECOVERED);
            return;
        }
        recordKpiEvent(snapshot, startedAtMs);
        recordOutcome(OUTCOME_FED);
    }

    /**
     * 服务端写 paper_trading_signal KPI 事件。
     * extra 使用 /api/cognition/kpi 与决策质量事实读取的公共字段，trigger 标记调度来源。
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
        extra.put("recoveredBarsTotal", snapshot.getFeedProgress().totalRecoveredBars());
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
                extra,
                snapshot.getTenantId());
    }

    private String normalizeSignalSource(String signalSource) {
        return signalSource == null || signalSource.isBlank() ? "SYSTEM" : signalSource;
    }

    private void recordOutcome(String outcome) {
        meterRegistry.counter("paper_trading.auto_feed.account", "outcome", outcome).increment();
    }
}
