package com.crypto.api.service;

import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.crypto.api.config.ModelProperties;
import com.crypto.api.dto.AuditHistory;
import com.crypto.api.entity.ModelRegistryAudit;
import com.crypto.api.entity.ModelRegistryEntryEntity;
import com.crypto.api.repository.ModelRegistryAuditMapper;
import com.crypto.api.repository.ModelRegistryEntryMapper;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentCaptor.forClass;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ModelVersionRegistryTest {

    @Test
    void publicationReadinessUsesTheJavaPublisherDefaultForAbsentOrEmptySelection() {
        ModelProperties properties = new ModelProperties();
        ModelVersionRegistry registry = new ModelVersionRegistry(properties);
        List<String> expected = List.of("1m", "5m", "15m", "1h");

        assertEquals(expected, registry.evaluateReadiness().featureTimeframes());
        properties.setFeatureTimeframes(null);
        assertEquals(expected, registry.evaluateReadiness().featureTimeframes());
        properties.setFeatureTimeframes(List.of());
        assertEquals(expected, registry.evaluateReadiness().featureTimeframes());
    }

    @Test
    void publicationReadinessReportsInvalidPeriodsAndReturnsOnlyUsablePeriods() {
        ModelProperties properties = new ModelProperties();
        properties.setFeatureTimeframes(List.of(" 5m ", "5m", "4h", " ", "1h", "0m"));

        ModelVersionRegistry.RegistryReadiness readiness = new ModelVersionRegistry(properties).evaluateReadiness();

        assertFalse(readiness.ready());
        assertEquals(List.of("5m", "1h"), readiness.featureTimeframes());
        assertTrue(readiness.reasons().containsAll(List.of(
                "featureTimeframe.invalid=4h", "featureTimeframe.invalid=<blank>", "featureTimeframe.invalid=0m")));
    }

    @Test
    void inferenceIdentityKeepsArtifactAndVersionFromOneRegistryRead() {
        ModelRegistryEntryMapper mapper = mock(ModelRegistryEntryMapper.class);
        ModelRegistryEntryEntity old = ModelRegistryEntryEntity.builder().modelVersion("v1")
                .trainingWindow("window-1").artifactSha256("a".repeat(64)).build();
        ModelRegistryEntryEntity next = ModelRegistryEntryEntity.builder().modelVersion("v2")
                .trainingWindow("window-2").artifactSha256("b".repeat(64)).build();
        when(mapper.selectOne(any())).thenReturn(old, next);
        ModelVersionRegistry registry = new ModelVersionRegistry(new ModelProperties(), mapper, null);

        assertEquals(new ModelVersionRegistry.InferenceIdentity("v1", "window-1", "a".repeat(64)), registry.inferenceIdentity("candidate"));
        assertEquals(new ModelVersionRegistry.InferenceIdentity("v2", "window-2", "b".repeat(64)), registry.inferenceIdentity("candidate"));
        verify(mapper, times(2)).selectOne(any());
    }

    @Test
    void inferenceIdentityDoesNotUseConfigurationWhenRegistryReadFails() {
        ModelRegistryEntryMapper mapper = mock(ModelRegistryEntryMapper.class);
        when(mapper.selectOne(any())).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("unavailable"));
        ModelVersionRegistry registry = new ModelVersionRegistry(new ModelProperties(), mapper, null);

        assertThrows(org.springframework.dao.DataAccessResourceFailureException.class, () -> registry.inferenceIdentity("candidate"));
    }

    @Test
    void mutationMethodsShouldBeTransactional() throws NoSuchMethodException {
        assertTransactional("registerModelArtifact", ModelVersionRegistry.ModelRegistryRegistration.class);
        assertTransactional("approveModelArtifact", ModelVersionRegistry.ModelRegistryTransitionRequest.class);
        assertTransactional("promoteModelArtifact", ModelVersionRegistry.ModelRegistryTransitionRequest.class);
        assertTransactional("rollbackModelArtifact", ModelVersionRegistry.ModelRegistryTransitionRequest.class);
    }

    @Test
    void shouldPreferPhysicalRegistryForModelVersionAndTrainingWindow() {
        ModelRegistryEntryMapper entryMapper = mock(ModelRegistryEntryMapper.class);
        ModelRegistryAuditMapper auditMapper = mock(ModelRegistryAuditMapper.class);
        ModelRegistryEntryEntity physical = ModelRegistryEntryEntity.builder()
                .role("baseline")
                .modelName("stat-v1")
                .modelVersion("stat-v1.physical-v2")
                .featureVersion("technical-1m-v1")
                .trainingWindow("walk-forward-2026q2")
                .artifactUri("s3://models/stat-v1.physical-v2.json")
                .artifactSha256("sha256-physical")
                .trainingDataset("clickhouse://ads_feature_snapshot_1m/2026q2")
                .status("ACTIVE")
                .build();
        when(entryMapper.selectOne(any())).thenReturn(physical);

        ModelVersionRegistry registry = new ModelVersionRegistry(new ModelProperties(), entryMapper, auditMapper);

        assertEquals("stat-v1.physical-v2", registry.modelVersion("stat-v1"));
        assertEquals("walk-forward-2026q2", registry.trainingWindow("stat-v1"));
        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<QueryWrapper<ModelRegistryEntryEntity>> query = forClass(QueryWrapper.class);
        verify(entryMapper, times(2)).selectOne(query.capture());
        assertTrue(query.getAllValues().stream().allMatch(wrapper ->
                wrapper.getSqlSegment().contains("status =")));
    }

    @Test
    void shouldExposeReadyPhysicalRegistrySnapshotWithAudits() {
        ModelRegistryEntryMapper entryMapper = mock(ModelRegistryEntryMapper.class);
        ModelRegistryAuditMapper auditMapper = mock(ModelRegistryAuditMapper.class);
        LocalDateTime now = LocalDateTime.now();
        List<ModelRegistryEntryEntity> entries = List.of(
                registryEntry("baseline", "stat-v1", "stat-v1.physical-v2", "ACTIVE", now),
                registryEntry("canary", "dl-v1", "dl-v1.physical-v2", "REGISTERED", now)
        );
        when(entryMapper.selectList(any())).thenReturn(entries);
        when(auditMapper.selectList(any())).thenReturn(List.of(ModelRegistryAudit.builder()
                .modelName("stat-v1")
                .modelVersion("stat-v1.physical-v2")
                .changeType("PROMOTED")
                .status("ACTIVE")
                .artifactUri("s3://models/stat-v1.physical-v2.json")
                .artifactSha256("sha256-stat-v1")
                .reason("scorecard-pass")
                .operator("mlops")
                .createdAt(now)
                .build()));

        ModelVersionRegistry registry = new ModelVersionRegistry(new ModelProperties(), entryMapper, auditMapper);

        ModelVersionRegistry.PhysicalRegistrySnapshot snapshot = registry.physicalRegistrySnapshot(10);

        assertTrue(snapshot.physicalRegistryEnabled());
        assertTrue(snapshot.ready());
        assertEquals(AuditHistory.Status.AVAILABLE, snapshot.auditStatus());
        assertEquals("PASS", snapshot.status());
        assertEquals(2, snapshot.entries().size());
        assertEquals(1, snapshot.audits().size());
        assertTrue(snapshot.reasons().isEmpty());
    }

    @Test
    void physicalRegistrySnapshotKeepsReadyEntriesWhenOnlyAuditReadFails() {
        ModelRegistryEntryMapper entryMapper = mock(ModelRegistryEntryMapper.class);
        ModelRegistryAuditMapper auditMapper = mock(ModelRegistryAuditMapper.class);
        LocalDateTime now = LocalDateTime.now();
        when(entryMapper.selectList(any())).thenReturn(List.of(
                registryEntry("baseline", "stat-v1", "stat-v1.active", "ACTIVE", now),
                registryEntry("canary", "dl-v1", "dl-v1.registered", "REGISTERED", now)));
        when(auditMapper.selectList(any())).thenReturn(List.of())
                .thenThrow(new DataAccessResourceFailureException("private MySQL detail"));
        ModelVersionRegistry registry = new ModelVersionRegistry(new ModelProperties(), entryMapper, auditMapper);

        ModelVersionRegistry.PhysicalRegistrySnapshot empty = registry.physicalRegistrySnapshot(10);
        ModelVersionRegistry.PhysicalRegistrySnapshot failed = registry.physicalRegistrySnapshot(10);

        assertEquals("PASS", empty.status());
        assertEquals("PASS", failed.status());
        assertEquals(empty.entries(), failed.entries());
        assertEquals(AuditHistory.Status.EMPTY, empty.auditStatus());
        assertEquals(AuditHistory.Status.UNAVAILABLE, failed.auditStatus());
        assertTrue(empty.audits().isEmpty());
        assertTrue(failed.audits().isEmpty());
    }

    @Test
    void physicalRegistrySnapshotShouldFailWhenRoleHasDuplicateActiveEntries() {
        ModelRegistryEntryMapper entryMapper = mock(ModelRegistryEntryMapper.class);
        ModelRegistryAuditMapper auditMapper = mock(ModelRegistryAuditMapper.class);
        LocalDateTime now = LocalDateTime.now();
        when(entryMapper.selectList(any())).thenReturn(List.of(
                registryEntry("baseline", "stat-v1", "stat-v1.old", "ACTIVE", now),
                registryEntry("baseline", "stat-v1", "stat-v1.new", "ACTIVE", now),
                registryEntry("canary", "dl-v1", "dl-v1.physical-v2", "REGISTERED", now)
        ));

        ModelVersionRegistry registry = new ModelVersionRegistry(new ModelProperties(), entryMapper, auditMapper);

        ModelVersionRegistry.PhysicalRegistrySnapshot snapshot = registry.physicalRegistrySnapshot(10);

        assertTrue(snapshot.physicalRegistryEnabled());
        assertEquals("FAIL", snapshot.status());
        assertTrue(snapshot.reasons().contains("baseline.active.duplicate=2"));
    }

    @Test
    void physicalRegistrySnapshotShouldFailWithoutExactlyOneActiveBaseline() {
        ModelRegistryEntryMapper entryMapper = mock(ModelRegistryEntryMapper.class);
        ModelRegistryAuditMapper auditMapper = mock(ModelRegistryAuditMapper.class);
        LocalDateTime now = LocalDateTime.now();
        when(entryMapper.selectList(any())).thenReturn(List.of(
                registryEntry("baseline", "stat-v1", "stat-v1.candidate", "REGISTERED", now),
                registryEntry("canary", "dl-v1", "dl-v1.candidate", "REGISTERED", now)
        ));

        ModelVersionRegistry registry = new ModelVersionRegistry(new ModelProperties(), entryMapper, auditMapper);

        ModelVersionRegistry.PhysicalRegistrySnapshot snapshot = registry.physicalRegistrySnapshot(10);

        assertEquals("FAIL", snapshot.status());
        assertTrue(snapshot.reasons().contains("baseline.active.required=0"));
    }

    @Test
    void evaluateReadinessShouldFailWhenPhysicalRegistryHasDuplicateActiveEntries() {
        ModelRegistryEntryMapper entryMapper = mock(ModelRegistryEntryMapper.class);
        ModelRegistryAuditMapper auditMapper = mock(ModelRegistryAuditMapper.class);
        LocalDateTime now = LocalDateTime.now();
        when(entryMapper.selectList(any())).thenReturn(List.of(
                registryEntry("baseline", "stat-v1", "stat-v1.old", "ACTIVE", now),
                registryEntry("baseline", "stat-v1", "stat-v1.new", "ACTIVE", now),
                registryEntry("canary", "dl-v1", "dl-v1.physical-v2", "REGISTERED", now)
        ));
        ModelVersionRegistry registry = new ModelVersionRegistry(new ModelProperties(), entryMapper, auditMapper);

        ModelVersionRegistry.RegistryReadiness readiness = registry.evaluateReadiness();

        assertEquals("FAIL", readiness.status());
        assertTrue(readiness.reasons().contains("baseline.active.duplicate=2"));
    }

    @Test
    void evaluateReadinessShouldFailWhenPhysicalRegistryReadFails() {
        ModelRegistryEntryMapper entryMapper = mock(ModelRegistryEntryMapper.class);
        ModelRegistryAuditMapper auditMapper = mock(ModelRegistryAuditMapper.class);
        when(entryMapper.selectList(any())).thenThrow(new IllegalStateException("model_registry_entries missing"));
        ModelVersionRegistry registry = new ModelVersionRegistry(new ModelProperties(), entryMapper, auditMapper);

        ModelVersionRegistry.RegistryReadiness readiness = registry.evaluateReadiness();
        ModelVersionRegistry.PhysicalRegistrySnapshot snapshot = registry.physicalRegistrySnapshot(10);

        assertEquals("FAIL", readiness.status());
        assertTrue(readiness.reasons().contains("physicalRegistry.readFailed"));
        assertEquals("FAIL", snapshot.status());
        assertTrue(snapshot.reasons().contains("physicalRegistry.readFailed"));
    }

    @Test
    void shouldRegisterPhysicalModelArtifactAndPersistAudit() {
        ModelRegistryEntryMapper entryMapper = mock(ModelRegistryEntryMapper.class);
        ModelRegistryAuditMapper auditMapper = mock(ModelRegistryAuditMapper.class);
        when(entryMapper.selectOne(any())).thenReturn(null);
        when(entryMapper.insert((ModelRegistryEntryEntity) any())).thenReturn(1);
        when(auditMapper.insert((ModelRegistryAudit) any())).thenReturn(1);
        ModelVersionRegistry registry = new ModelVersionRegistry(new ModelProperties(), entryMapper, auditMapper);

        ModelVersionRegistry.PhysicalModelRegistryEntry registered = registry.registerModelArtifact(
                new ModelVersionRegistry.ModelRegistryRegistration(
                        "canary",
                        "dl-v1",
                        "dl-v1.real-20260430",
                        "technical-1m-v1",
                        "2026-04-01..2026-04-30",
                        "crypto-api-service/src/main/resources/models/signal_model.json",
                        "sha256-real",
                        "clickhouse://crypto_analytics/ads_feature_snapshot_1m+dws_kline_1m",
                        "{\"accuracy\":0.61}",
                        "TRAINED",
                        "mlops",
                        "training manifest"));

        var entryCaptor = forClass(ModelRegistryEntryEntity.class);
        var auditCaptor = forClass(ModelRegistryAudit.class);
        verify(entryMapper).insert(entryCaptor.capture());
        verify(auditMapper).insert(auditCaptor.capture());
        assertEquals("dl-v1.real-20260430", registered.modelVersion());
        assertEquals("TRAINED", registered.status());
        assertEquals("sha256-real", entryCaptor.getValue().getArtifactSha256());
        assertEquals("REGISTERED", auditCaptor.getValue().getChangeType());
    }

    @Test
    void registrationShouldFailClosedWhenRequiredAuditCannotBePersisted() {
        ModelRegistryEntryMapper entryMapper = mock(ModelRegistryEntryMapper.class);
        ModelRegistryAuditMapper auditMapper = mock(ModelRegistryAuditMapper.class);
        when(entryMapper.selectOne(any())).thenReturn(null);
        when(entryMapper.insert((ModelRegistryEntryEntity) any())).thenReturn(1);
        when(auditMapper.insert((ModelRegistryAudit) any())).thenThrow(new IllegalStateException("audit unavailable"));
        ModelVersionRegistry registry = new ModelVersionRegistry(new ModelProperties(), entryMapper, auditMapper);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> registry.registerModelArtifact(new ModelVersionRegistry.ModelRegistryRegistration(
                        "canary",
                        "dl-v1",
                        "dl-v1.audit-failure",
                        "technical-1m-v1",
                        "2026-04-01..2026-04-30",
                        "crypto-api-service/src/main/resources/models/signal_model.json",
                        "sha256-audit-failure",
                        "clickhouse://crypto_analytics/ads_feature_snapshot_1m+dws_kline_1m",
                        "{\"accuracy\":0.61}",
                        "TRAINED",
                        "mlops",
                        "audit failure regression")));

        assertTrue(error.getMessage().contains("audit unavailable"));
        verify(entryMapper).insert((ModelRegistryEntryEntity) any());
        verify(auditMapper).insert((ModelRegistryAudit) any());
    }

    @Test
    void genericRegistrationShouldRejectCandidateRoleRegardlessOfStatus() {
        ModelRegistryEntryMapper entryMapper = mock(ModelRegistryEntryMapper.class);
        ModelRegistryAuditMapper auditMapper = mock(ModelRegistryAuditMapper.class);
        ModelVersionRegistry registry = new ModelVersionRegistry(new ModelProperties(), entryMapper, auditMapper);

        BusinessException error = assertThrows(BusinessException.class,
                () -> registry.registerModelArtifact(new ModelVersionRegistry.ModelRegistryRegistration(
                        "candidate", "dl-v1", "dl-v1.bypass", "technical-1m-v1",
                        "2026-04-01..2026-04-30", "s3://models/bypass.json", "sha256-bypass",
                        "clickhouse://dataset", "{}", "TRAINED", "mlops", "bypass attempt")));

        assertTrue(error.getMessage().contains("controlled training run"));
        verify(entryMapper, never()).insert((ModelRegistryEntryEntity) any());
    }

    @Test
    void registrationShouldRejectDirectActiveStatus() {
        ModelRegistryEntryMapper entryMapper = mock(ModelRegistryEntryMapper.class);
        ModelRegistryAuditMapper auditMapper = mock(ModelRegistryAuditMapper.class);
        ModelVersionRegistry registry = new ModelVersionRegistry(new ModelProperties(), entryMapper, auditMapper);

        BusinessException error = assertThrows(BusinessException.class, () -> registry.registerModelArtifact(
                new ModelVersionRegistry.ModelRegistryRegistration(
                        "canary",
                        "dl-v1",
                        "dl-v1.hotfix-20260501",
                        "technical-1m-v1",
                        "2026-04-01..2026-04-30",
                        "crypto-api-service/src/main/resources/models/signal_model.json",
                        "sha256-hotfix",
                        "clickhouse://crypto_analytics/ads_feature_snapshot_1m+dws_kline_1m",
                        "{\"hitRate\":0.64}",
                        "ACTIVE",
                        "mlops",
                        "emergency promotion")));

        assertTrue(error.getMessage().contains("registration status"));
    }

    @Test
    void registrationReplayMustBeIdempotentAndArtifactIdentityImmutable() {
        ModelRegistryEntryMapper entryMapper = mock(ModelRegistryEntryMapper.class);
        ModelRegistryAuditMapper auditMapper = mock(ModelRegistryAuditMapper.class);
        ModelRegistryEntryEntity existing = registryEntry(
                "canary", "dl-v1", "dl-v1.real-20260430", "TRAINED", LocalDateTime.now());
        when(entryMapper.selectOne(any())).thenReturn(existing);
        ModelVersionRegistry registry = new ModelVersionRegistry(new ModelProperties(), entryMapper, auditMapper);
        ModelVersionRegistry.ModelRegistryRegistration exact = registrationFor(existing, existing.getArtifactSha256());

        ModelVersionRegistry.PhysicalModelRegistryEntry replayed = registry.registerModelArtifact(exact);

        assertEquals(existing.getArtifactSha256(), replayed.artifactSha256());
        verify(entryMapper, never()).updateById((ModelRegistryEntryEntity) any());
        verify(entryMapper, never()).insert((ModelRegistryEntryEntity) any());
        verify(auditMapper, never()).insert((ModelRegistryAudit) any());

        ModelVersionRegistry.ModelRegistryRegistration changed = registrationFor(existing, "sha256-different");
        assertEquals(BizCode.RESOURCE_CONFLICT.getCode(),
                assertThrows(BusinessException.class, () -> registry.registerModelArtifact(changed)).getBizCode());
        verify(entryMapper, never()).updateById((ModelRegistryEntryEntity) any());
    }

    @Test
    void shouldApprovePhysicalModelArtifactAndPersistOperatorAudit() {
        ModelRegistryEntryMapper entryMapper = mock(ModelRegistryEntryMapper.class);
        ModelRegistryAuditMapper auditMapper = mock(ModelRegistryAuditMapper.class);
        ModelRegistryEntryEntity trained = registryEntry(
                "candidate", "dl-v1", "dl-v1.real-20260430", "CANDIDATE", LocalDateTime.now());
        when(entryMapper.selectList(any())).thenReturn(List.of(trained));
        when(entryMapper.updateById((ModelRegistryEntryEntity) any())).thenReturn(1);
        when(auditMapper.insert((ModelRegistryAudit) any())).thenReturn(1);
        ModelVersionRegistry registry = new ModelVersionRegistry(new ModelProperties(), entryMapper, auditMapper);

        ModelVersionRegistry.ModelRegistryTransitionResult result = registry.approveModelArtifact(
                new ModelVersionRegistry.ModelRegistryTransitionRequest(
                        "candidate",
                        "dl-v1",
                        "dl-v1.real-20260430",
                        "mlops-reviewer",
                        "scorecard passed"));

        var entryCaptor = forClass(ModelRegistryEntryEntity.class);
        var auditCaptor = forClass(ModelRegistryAudit.class);
        verify(entryMapper).updateById(entryCaptor.capture());
        verify(auditMapper).insert(auditCaptor.capture());
        assertEquals("APPROVE", result.action());
        assertEquals("APPROVED", result.target().status());
        assertEquals("APPROVED", entryCaptor.getValue().getStatus());
        assertEquals("mlops", entryCaptor.getValue().getRegisteredBy());
        assertEquals("APPROVED", auditCaptor.getValue().getChangeType());
        assertEquals("mlops-reviewer", auditCaptor.getValue().getOperator());
    }

    @Test
    void shouldPromotePhysicalModelArtifactAndRetirePreviousActivePeer() {
        ModelRegistryEntryMapper entryMapper = mock(ModelRegistryEntryMapper.class);
        ModelRegistryAuditMapper auditMapper = mock(ModelRegistryAuditMapper.class);
        LocalDateTime now = LocalDateTime.now();
        ModelRegistryEntryEntity previous = registryEntry("canary", "dl-v1", "dl-v1.old", "ACTIVE", now);
        previous.setId(10L);
        ModelRegistryEntryEntity candidate = registryEntry("canary", "dl-v1", "dl-v1.new", "APPROVED", now);
        candidate.setId(11L);
        when(entryMapper.selectList(any()))
                .thenReturn(List.of(candidate))
                .thenReturn(List.of(previous));
        when(entryMapper.updateById((ModelRegistryEntryEntity) any())).thenReturn(1);
        when(auditMapper.insert((ModelRegistryAudit) any())).thenReturn(1);
        ModelVersionRegistry registry = new ModelVersionRegistry(new ModelProperties(), entryMapper, auditMapper);

        ModelVersionRegistry.ModelRegistryTransitionResult result = registry.promoteModelArtifact(
                new ModelVersionRegistry.ModelRegistryTransitionRequest(
                        "canary",
                        "dl-v1",
                        "dl-v1.new",
                        "mlops-lead",
                        "manual approval after outcome gate"));

        var entryCaptor = forClass(ModelRegistryEntryEntity.class);
        var auditCaptor = forClass(ModelRegistryAudit.class);
        verify(entryMapper, times(2)).updateById(entryCaptor.capture());
        verify(auditMapper, times(2)).insert(auditCaptor.capture());
        assertEquals("PROMOTE", result.action());
        assertEquals("ACTIVE", result.target().status());
        assertEquals(1, result.retiredEntries().size());
        assertEquals("RETIRED", result.retiredEntries().getFirst().status());
        assertTrue(entryCaptor.getAllValues().stream().anyMatch(entry -> "RETIRED".equals(entry.getStatus())));
        assertTrue(entryCaptor.getAllValues().stream().anyMatch(entry -> "ACTIVE".equals(entry.getStatus())));
        assertTrue(auditCaptor.getAllValues().stream().anyMatch(audit -> "RETIRED".equals(audit.getChangeType())));
        assertTrue(auditCaptor.getAllValues().stream().anyMatch(audit -> "PROMOTED".equals(audit.getChangeType())));
    }

    @Test
    void promotionShouldRejectArtifactThatWasNotApproved() {
        ModelRegistryEntryMapper entryMapper = mock(ModelRegistryEntryMapper.class);
        ModelRegistryAuditMapper auditMapper = mock(ModelRegistryAuditMapper.class);
        when(entryMapper.selectList(any())).thenReturn(List.of(
                registryEntry("canary", "dl-v1", "dl-v1.unapproved", "TRAINED", LocalDateTime.now())));
        ModelVersionRegistry registry = new ModelVersionRegistry(new ModelProperties(), entryMapper, auditMapper);

        BusinessException error = assertThrows(BusinessException.class, () -> registry.promoteModelArtifact(
                new ModelVersionRegistry.ModelRegistryTransitionRequest(
                        "canary", "dl-v1", "dl-v1.unapproved", "mlops", "bypass approval")));

        assertEquals(BizCode.RESOURCE_CONFLICT.getCode(), error.getBizCode());
        assertTrue(error.getMessage().contains("requires status [APPROVED]"));
    }

    @Test
    void rollbackShouldOnlyReactivateRetiredArtifact() {
        ModelRegistryEntryMapper entryMapper = mock(ModelRegistryEntryMapper.class);
        ModelRegistryAuditMapper auditMapper = mock(ModelRegistryAuditMapper.class);
        when(entryMapper.selectList(any())).thenReturn(List.of(
                registryEntry("canary", "dl-v1", "dl-v1.registered", "REGISTERED", LocalDateTime.now())));
        ModelVersionRegistry registry = new ModelVersionRegistry(new ModelProperties(), entryMapper, auditMapper);

        BusinessException error = assertThrows(BusinessException.class, () -> registry.rollbackModelArtifact(
                new ModelVersionRegistry.ModelRegistryTransitionRequest(
                        "canary", "dl-v1", "dl-v1.registered", "mlops", "invalid rollback")));

        assertEquals(BizCode.RESOURCE_CONFLICT.getCode(), error.getBizCode());
        assertTrue(error.getMessage().contains("requires status [RETIRED]"));
    }

    private ModelVersionRegistry.ModelRegistryRegistration registrationFor(ModelRegistryEntryEntity entry,
            String artifactSha256) {
        return new ModelVersionRegistry.ModelRegistryRegistration(entry.getRole(), entry.getModelName(),
                entry.getModelVersion(), entry.getFeatureVersion(), entry.getTrainingWindow(), entry.getArtifactUri(),
                artifactSha256, entry.getTrainingDataset(), entry.getMetricsJson(), entry.getStatus(),
                entry.getRegisteredBy(), "idempotent replay");
    }

    private ModelRegistryEntryEntity registryEntry(String role, String modelName, String version, String status, LocalDateTime now) {
        return ModelRegistryEntryEntity.builder()
                .role(role)
                .modelName(modelName)
                .modelVersion(version)
                .featureVersion("technical-1m-v1")
                .trainingWindow("walk-forward-2026q2")
                .artifactUri("s3://models/" + version + ".json")
                .artifactSha256("sha256-" + modelName)
                .trainingDataset("clickhouse://ads_feature_snapshot_1m/2026q2")
                .metricsJson("{}")
                .status(status)
                .registeredBy("mlops")
                .createdAt(now)
                .updatedAt(now)
                .build();
    }

    private void assertTransactional(String methodName, Class<?> parameterType) throws NoSuchMethodException {
        Method method = ModelVersionRegistry.class.getMethod(methodName, parameterType);
        assertTrue(method.isAnnotationPresent(Transactional.class));
    }
}
