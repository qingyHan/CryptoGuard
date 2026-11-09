package com.crypto.api.service;

import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;

import com.crypto.api.entity.ModelShadowComparisonEntity;
import com.crypto.api.entity.ModelTrainingRunEntity;
import com.crypto.api.repository.ModelShadowComparisonMapper;
import com.crypto.api.repository.ModelTrainingRunMapper;
import com.crypto.common.utils.DateTimeUtil;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.concurrent.TimeUnit;

/**
 * 将训练治理状态变更限制在短事务内；外部进程、ClickHouse 与候选模型推断不得进入这些事务。
 */
@Service
public class ModelTrainingPersistenceService {

    private final ModelTrainingRunMapper trainingRunMapper;
    private final ModelShadowComparisonMapper shadowComparisonMapper;
    private final ModelVersionRegistry modelVersionRegistry;

    public ModelTrainingPersistenceService(ModelTrainingRunMapper trainingRunMapper,
            ModelShadowComparisonMapper shadowComparisonMapper,
            ModelVersionRegistry modelVersionRegistry) {
        this.trainingRunMapper = trainingRunMapper;
        this.shadowComparisonMapper = shadowComparisonMapper;
        this.modelVersionRegistry = modelVersionRegistry;
    }

    @Transactional(rollbackFor = Exception.class)
    public TrainingLeaseBudget createRunning(ModelTrainingRunEntity run, long leaseDurationMs,
            long lifecycleTimeoutMs) {
        trainingRunMapper.failExpiredRunning();
        long observedBeforeQueryNanos = System.nanoTime();
        try {
            requireAffected(trainingRunMapper.insertLeasedRunning(
                    run, toMicros(leaseDurationMs), toMicros(lifecycleTimeoutMs)),
                    "training run could not be created");
        } catch (DuplicateKeyException ex) {
            throw new BusinessException(BizCode.RESOURCE_CONFLICT,
                    "another controlled training run is already active", ex);
        }
        ModelTrainingRunMapper.TrainingLeaseTiming timing =
                trainingRunMapper.selectOwnedTiming(run.getRunId(), run.getLeaseToken());
        if (timing == null) {
            throw new ModelTrainingGovernanceService.TrainingLeaseLostException(
                    "training run lease timing could not be confirmed");
        }
        return new TrainingLeaseBudget(
                saturatedAdd(observedBeforeQueryNanos,
                        TimeUnit.MICROSECONDS.toNanos(timing.getLeaseRemainingMicros())),
                saturatedAdd(observedBeforeQueryNanos,
                        TimeUnit.MICROSECONDS.toNanos(timing.getLifecycleRemainingMicros())));
    }

    public boolean renewLease(String runId, String leaseToken, long leaseDurationMs) {
        return trainingRunMapper.renewLease(runId, leaseToken, toMicros(leaseDurationMs)) == 1;
    }

    @Transactional(rollbackFor = Exception.class)
    public int reconcileExpiredRunning() {
        return trainingRunMapper.failExpiredRunning();
    }

    @Transactional(rollbackFor = Exception.class)
    public ModelVersionRegistry.PhysicalModelRegistryEntry completeCandidate(ModelTrainingRunEntity run,
            ModelVersionRegistry.ModelRegistryRegistration registration) {
        int affected = trainingRunMapper.completeOwnedCandidate(run);
        if (affected != 1) {
            throw new ModelTrainingGovernanceService.TrainingLeaseLostException(
                    "training run lease or lifecycle deadline is no longer valid");
        }
        return modelVersionRegistry.registerControlledCandidate(registration, run.getRunId());
    }

    @Transactional(rollbackFor = Exception.class)
    public void fail(ModelTrainingRunEntity run, String failureCode, String reason) {
        int affected = trainingRunMapper.failOwned(
                run.getRunId(), run.getLeaseToken(), failureCode, reason);
        if (affected != 1) {
            throw new ModelTrainingGovernanceService.TrainingLeaseLostException(
                    "training failure state could not be persisted because the lease is no longer owned");
        }
        run.setStatus("FAILED");
        run.setFailureCode(failureCode);
        run.setFailureReason(reason);
        run.setCompletedAt(DateTimeUtil.nowUtc());
        run.setUpdatedAt(run.getCompletedAt());
    }

    @Transactional(rollbackFor = Exception.class)
    public void recordShadowComparison(ModelShadowComparisonEntity comparison) {
        requireAffected(shadowComparisonMapper.insert(comparison), "shadow comparison audit could not be persisted");
    }

    private long toMicros(long durationMs) {
        if (durationMs <= 0L || durationMs > 3_600_000L) {
            throw new IllegalArgumentException("training lifecycle duration is outside the controlled range");
        }
        return Math.multiplyExact(durationMs, 1000L);
    }

    private long saturatedAdd(long left, long right) {
        try {
            return Math.addExact(left, right);
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE;
        }
    }

    private void requireAffected(int affected, String message) {
        if (affected != 1) {
            throw new IllegalStateException(message);
        }
    }

    public record TrainingLeaseBudget(long leaseExpiryNanos, long lifecycleDeadlineNanos) {
    }
}
