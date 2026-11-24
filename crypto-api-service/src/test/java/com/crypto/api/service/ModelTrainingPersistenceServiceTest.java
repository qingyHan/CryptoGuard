package com.crypto.api.service;

import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.entity.ModelTrainingRunEntity;
import com.crypto.api.repository.ModelShadowComparisonMapper;
import com.crypto.api.repository.ModelTrainingRunMapper;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ModelTrainingPersistenceServiceTest {

    @Test
    void admissionAndTerminalChangesMustUseShortTransactions() throws Exception {
        assertTransactional("createRunning", ModelTrainingRunEntity.class, long.class, long.class);
        assertTransactional("completeCandidate", ModelTrainingRunEntity.class,
                ModelVersionRegistry.ModelRegistryRegistration.class);
        assertTransactional("fail", ModelTrainingRunEntity.class, String.class, String.class);
        assertTransactional("reconcileExpiredRunning");
    }

    @Test
    void admissionShouldPersistBothDeadlinesAndTranslateDatabaseRemainingTime() {
        ModelTrainingRunMapper mapper = mock(ModelTrainingRunMapper.class);
        when(mapper.insertLeasedRunning(any(), anyLong(), anyLong())).thenReturn(1);
        ModelTrainingRunMapper.TrainingLeaseTiming timing = new ModelTrainingRunMapper.TrainingLeaseTiming();
        timing.setLeaseRemainingMicros(100_000L);
        timing.setLifecycleRemainingMicros(200_000L);
        when(mapper.selectOwnedTiming("train-1", "lease-1")).thenReturn(timing);
        ModelTrainingPersistenceService service = service(mapper, mock(ModelVersionRegistry.class));
        ModelTrainingRunEntity run = ModelTrainingRunEntity.builder()
                .runId("train-1")
                .leaseToken("lease-1")
                .build();
        long before = System.nanoTime();

        ModelTrainingPersistenceService.TrainingLeaseBudget budget =
                service.createRunning(run, 120_000L, 300_000L);
        long after = System.nanoTime();

        verify(mapper).insertLeasedRunning(run, 120_000_000L, 300_000_000L);
        verify(mapper).selectOwnedTiming("train-1", "lease-1");
        assertTrue(budget.leaseExpiryNanos() >= before + 100_000_000L);
        assertTrue(budget.leaseExpiryNanos() <= after + 100_000_000L);
        assertTrue(budget.lifecycleDeadlineNanos() >= before + 200_000_000L);
        assertTrue(budget.lifecycleDeadlineNanos() <= after + 200_000_000L);
    }

    @Test
    void admissionShouldReapExpiredRunsBeforeDatabaseArbitratesRunningSlot() {
        ModelTrainingRunMapper mapper = mock(ModelTrainingRunMapper.class);
        when(mapper.insertLeasedRunning(any(), anyLong(), anyLong()))
                .thenThrow(new DuplicateKeyException("running slot occupied"));
        ModelTrainingPersistenceService service = service(mapper, mock(ModelVersionRegistry.class));
        ModelTrainingRunEntity run = ModelTrainingRunEntity.builder()
                .runId("train-1")
                .leaseToken("lease-1")
                .build();

        BusinessException conflict = assertThrows(BusinessException.class,
                () -> service.createRunning(run, 120_000, 300_000));

        assertEquals(BizCode.RESOURCE_CONFLICT.getCode(), conflict.getBizCode());
        verify(mapper).failExpiredRunning();
        verify(mapper).insertLeasedRunning(run, 120_000_000L, 300_000_000L);
    }

    @Test
    void staleOwnerMustBeFencedFromRenewalFailureAndCompletion() {
        ModelTrainingRunMapper mapper = mock(ModelTrainingRunMapper.class);
        when(mapper.renewLease("train-1", "stale-token", 120_000_000L)).thenReturn(0);
        when(mapper.failOwned("train-1", "stale-token", "FAILED", "reason")).thenReturn(0);
        when(mapper.completeOwnedCandidate(any())).thenReturn(0);
        ModelVersionRegistry registry = mock(ModelVersionRegistry.class);
        ModelTrainingPersistenceService service = service(mapper, registry);
        ModelTrainingRunEntity run = ModelTrainingRunEntity.builder()
                .runId("train-1")
                .leaseToken("stale-token")
                .build();

        assertTrue(!service.renewLease("train-1", "stale-token", 120_000));
        assertThrows(ModelTrainingGovernanceService.TrainingLeaseLostException.class,
                () -> service.fail(run, "FAILED", "reason"));
        assertThrows(ModelTrainingGovernanceService.TrainingLeaseLostException.class,
                () -> service.completeCandidate(run, registration()));
        verify(registry, org.mockito.Mockito.never()).registerControlledCandidate(any(), any());
    }

    @Test
    void failedRunSnapshotShouldIncludeTerminalTimestamp() {
        ModelTrainingRunMapper mapper = mock(ModelTrainingRunMapper.class);
        when(mapper.failOwned("train-1", "lease-1", "TRAINING_PROCESS_FAILED", "reason")).thenReturn(1);
        ModelTrainingPersistenceService service = service(mapper, mock(ModelVersionRegistry.class));
        ModelTrainingRunEntity run = ModelTrainingRunEntity.builder()
                .runId("train-1")
                .leaseToken("lease-1")
                .build();

        service.fail(run, "TRAINING_PROCESS_FAILED", "reason");

        assertEquals("FAILED", run.getStatus());
        assertTrue(run.getCompletedAt() != null);
        assertEquals(run.getCompletedAt(), run.getUpdatedAt());
    }

    @Test
    void completionShouldRegisterOnlyAfterOwnedTransitionSucceeds() {
        ModelTrainingRunMapper mapper = mock(ModelTrainingRunMapper.class);
        when(mapper.completeOwnedCandidate(any())).thenReturn(1);
        ModelVersionRegistry registry = mock(ModelVersionRegistry.class);
        ModelTrainingPersistenceService service = service(mapper, registry);
        ModelTrainingRunEntity run = ModelTrainingRunEntity.builder()
                .runId("train-1")
                .leaseToken("lease-1")
                .build();

        service.completeCandidate(run, registration());

        verify(registry).registerControlledCandidate(any(), org.mockito.ArgumentMatchers.eq("train-1"));
    }

    private ModelTrainingPersistenceService service(ModelTrainingRunMapper mapper, ModelVersionRegistry registry) {
        return new ModelTrainingPersistenceService(mapper, mock(ModelShadowComparisonMapper.class), registry);
    }

    private ModelVersionRegistry.ModelRegistryRegistration registration() {
        return new ModelVersionRegistry.ModelRegistryRegistration(
                "candidate", "dl-v1", "dl-v1.real-1", "technical-1m-v1",
                "2026-07-01..2026-07-31", "/tmp/model.json", "hash",
                "clickhouse://dataset", "{}", "CANDIDATE", "ops", "validated run");
    }

    private void assertTransactional(String methodName, Class<?>... parameterTypes) throws Exception {
        Method method = ModelTrainingPersistenceService.class.getMethod(methodName, parameterTypes);
        assertTrue(method.isAnnotationPresent(Transactional.class));
    }
}
