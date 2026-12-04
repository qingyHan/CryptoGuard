package com.crypto.api.service.support;

import com.crypto.api.dto.PaperTradingRealtimeFeedRequest;
import com.crypto.api.dto.Trade;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.common.utils.DateTimeUtil;
import org.springframework.stereotype.Service;

import java.util.Objects;

/** 手动与后台实时推进共用的读、计算、条件提交流程，本身不持有数据库事务。 */
@Service
public class PaperTradingFeedService {
    private final PaperTradingPersistenceService persistence;
    private final PaperTradingFeedPlanner planner;

    public PaperTradingFeedService(PaperTradingPersistenceService persistence, PaperTradingFeedPlanner planner) {
        this.persistence = persistence;
        this.planner = planner;
    }

    public boolean supportsStrategy(String type) {
        return planner.supportsStrategy(type);
    }

    public PaperTradingSnapshot feed(String accountId, PaperTradingRealtimeFeedRequest request) {
        return feed(accountId, request, false);
    }

    public PaperTradingSnapshot feedSystem(String accountId) {
        return feed(accountId, null, true);
    }

    private PaperTradingSnapshot feed(String accountId, PaperTradingRealtimeFeedRequest request, boolean system) {
        PaperTradingSnapshot base = system ? persistence.loadSnapshotSystem(accountId) : persistence.loadSnapshot(accountId);
        if (!PaperTradingPersistenceService.STATUS_RUNNING.equals(base.getStatus())) {
            throw new BusinessException(BizCode.PAPER_ACCOUNT_STOPPED, "paper trading account is stopped");
        }
        PaperTradingFeedPlan plan = planner.plan(base, request);
        var engine = PaperTradingEngine.restore(base.getAccountId(), base.getSymbol(), base.getStrategyType(),
                base.getParams(), base.getEngineState(), new PaperTradingEngine.FeedState(base.getFeedMode(),
                        base.getInterval(), base.getSignal(), base.getSignalSource(), base.getDataSource(), base.getDataFreshnessMs()));
        if (!Objects.equals(engine.snapshot().getLastBarTimestamp(), base.getLastBarTimestamp())) {
            throw new IllegalStateException("Persisted paper trading progress does not match its engine state");
        }
        int previousCount = engine.snapshotState().getResult().getTrades().size();
        if (base.getResult() == null || base.getResult().getTrades() == null
                || base.getResult().getTrades().size() != previousCount) {
            throw new IllegalStateException("Persisted paper trading trades do not match its engine state");
        }
        for (PaperTradingFeedPlan.Bar bar : plan.bars()) {
            int before = engine.snapshotState().getResult().getTrades().size();
            PaperTradingSnapshot advanced = engine.onBar(bar.input());
            if (!Boolean.TRUE.equals(advanced.getAccepted())) {
                throw new IllegalStateException("Prepared paper trading input did not advance its engine");
            }
            long calculatedAt = DateTimeUtil.nowUtcInstant().toEpochMilli();
            for (int index = before; index < advanced.getResult().getTrades().size(); index++) {
                Trade trade = advanced.getResult().getTrades().get(index);
                trade.setCalculationMode(bar.recovery() ? Trade.CalculationMode.RECOVERY : Trade.CalculationMode.REALTIME);
                trade.setCalculatedAt(calculatedAt);
            }
        }
        PaperTradingSnapshot next = engine.snapshot();
        next.setFeedMode("REALTIME");
        // 不以一次失败的实时请求改写旧账户的周期证据。
        next.setInterval(plan.bars().isEmpty() ? base.getInterval()
                : PaperTradingInterval.parse(base.getParams().getInterval()).value());
        next.setSourceBacktestRunId(base.getSourceBacktestRunId());
        next.setSourceDataVersion(base.getSourceDataVersion());
        next.setSourceCodeVersion(base.getSourceCodeVersion());
        var progress = plan.progress();
        if (progress.recoveredBars() > 0) {
            // 查询目标按检查时刻冻结，实际补算时间在计算完成后记录。
            progress = new PaperTradingFeedProgress(progress.status(), progress.reason(), progress.evaluatedAt(),
                    progress.targetBarTimestamp(), progress.nextBarTimestamp(), progress.processedBars(),
                    progress.recoveredBars(), progress.totalRecoveredBars(), DateTimeUtil.nowUtcInstant().toEpochMilli(),
                    progress.lastRecoveryFrom(), progress.lastRecoveryTo());
        }
        next.setFeedProgress(progress);
        next.setAccepted(!plan.bars().isEmpty());
        next.setRejectReason(plan.bars().isEmpty() && plan.progress().reason() != null
                ? plan.progress().reason() == PaperTradingFeedProgress.Reason.NO_NEW_BAR
                    ? "DUPLICATE" : plan.progress().reason().name()
                : null);
        PaperTradingPersistenceService.PreparedFeed prepared = persistence.prepareFeed(base.getLastBarTimestamp(), previousCount, next);
        if (system) {
            persistence.commitFeedSystem(prepared);
        } else {
            persistence.commitFeed(prepared);
        }
        next.setTenantId(prepared.position().getTenantId());
        next.setUpdatedAt(DateTimeUtil.utcDateTimeToTimestamp(prepared.position().getUpdatedAt()));
        return next;
    }
}
