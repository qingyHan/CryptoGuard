package com.crypto.api.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.crypto.api.config.StorageGovernanceProperties;
import com.crypto.api.entity.LifecycleJobRun;
import com.crypto.api.entity.StorageUsageSnapshot;
import com.crypto.api.repository.LifecycleJobRunMapper;
import com.crypto.api.repository.StorageUsageSnapshotMapper;
import com.crypto.common.utils.DateTimeUtil;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.function.Supplier;

/** 清理执行的持久认领边界；短事务内不调用其他存储或文件系统。 */
@Component
public final class StorageLifecycleJobStore {
    public record Claim(LifecycleJobRun run, String token) {}

    static final class OwnershipLostException extends IllegalStateException {
        private static final long serialVersionUID = 1L;
        OwnershipLostException() { super("生命周期任务已被其他执行者接管"); }
    }

    private final LifecycleJobRunMapper runs;
    private final StorageUsageSnapshotMapper snapshots;
    private final TransactionTemplate transaction;
    private final Duration lease;
    private final Supplier<LocalDateTime> clock;

    @Autowired
    public StorageLifecycleJobStore(LifecycleJobRunMapper runs, StorageUsageSnapshotMapper snapshots,
            PlatformTransactionManager manager, StorageGovernanceProperties properties) {
        this(runs, snapshots, manager, properties, DateTimeUtil::nowUtc);
    }

    StorageLifecycleJobStore(LifecycleJobRunMapper runs, StorageUsageSnapshotMapper snapshots,
            PlatformTransactionManager manager, StorageGovernanceProperties properties, Supplier<LocalDateTime> clock) {
        if (properties.getLifecycleLeaseMs() <= 0) throw new IllegalArgumentException("crypto.storage.lifecycle-lease-ms must be positive");
        this.runs = runs;
        this.snapshots = snapshots;
        this.clock = clock;
        this.lease = Duration.ofMillis(properties.getLifecycleLeaseMs());
        transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    Claim create(LifecycleJobRun run) {
        return transaction.execute(tx -> {
            Claim claim = assign(run);
            if (runs.insert(run) != 1) throw new IllegalStateException("生命周期任务创建失败");
            return claim;
        });
    }

    Claim claimExpired() {
        return transaction.execute(tx -> {
            LifecycleJobRun run = runs.selectOne(new QueryWrapper<LifecycleJobRun>().eq("status", LifecycleJobRun.STATUS_RUNNING)
                    .and(q -> q.isNull("lease_until").or().le("lease_until", clock.get()))
                    .orderByAsc("lease_until", "id").last("LIMIT 1 FOR UPDATE SKIP LOCKED"));
            if (run == null) return null;
            Claim claim = assign(run);
            if (runs.updateById(run) != 1) throw new IllegalStateException("生命周期任务接管失败");
            return claim;
        });
    }

    private Claim assign(LifecycleJobRun run) {
        run.setClaimToken(UUID.randomUUID().toString());
        run.setLeaseUntil(clock.get().plus(lease));
        run.setAttemptCount((run.getAttemptCount() == null ? 0 : run.getAttemptCount()) + 1);
        run.setBytesBefore(null);
        run.setBytesAfter(null);
        run.setReclaimedBytes(null);
        run.setEndAt(null);
        run.setErrorSummary(null);
        run.setUpdatedAt(clock.get());
        return new Claim(run, run.getClaimToken());
    }

    void heartbeat(Claim claim) {
        transaction.executeWithoutResult(tx -> {
            claim.run().setLeaseUntil(clock.get().plus(lease));
            claim.run().setUpdatedAt(clock.get());
            if (runs.update(claim.run(), owned(claim)) != 1) throw new OwnershipLostException();
        });
    }

    void complete(Claim claim, StorageUsageSnapshot snapshot) {
        transaction.executeWithoutResult(tx -> {
            claim.run().setClaimToken(null);
            claim.run().setLeaseUntil(null);
            if (runs.update(claim.run(), owned(claim)) != 1) throw new OwnershipLostException();
            if (snapshot != null && snapshots.insert(snapshot) != 1) throw new IllegalStateException("生命周期快照写入失败");
        });
    }

    private UpdateWrapper<LifecycleJobRun> owned(Claim claim) {
        return new UpdateWrapper<LifecycleJobRun>().eq("job_id", claim.run().getJobId())
                .eq("status", LifecycleJobRun.STATUS_RUNNING).eq("claim_token", claim.token());
    }
}
