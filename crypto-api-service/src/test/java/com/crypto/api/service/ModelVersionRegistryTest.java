package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import com.crypto.api.entity.ModelRegistryAudit;
import com.crypto.api.entity.ModelRegistryEntryEntity;
import com.crypto.api.repository.ModelRegistryAuditMapper;
import com.crypto.api.repository.ModelRegistryEntryMapper;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentCaptor.forClass;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ModelVersionRegistryTest {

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
                .featureVersion("technical-1m-v2")
                .trainingWindow("walk-forward-2026q2")
                .artifactUri("s3://models/stat-v1.physical-v2.onnx")
                .artifactSha256("sha256-physical")
                .trainingDataset("clickhouse://ads_feature_snapshot_1m/2026q2")
                .status("ACTIVE")
                .build();
        when(entryMapper.selectOne(any())).thenReturn(physical);

        ModelVersionRegistry registry = new ModelVersionRegistry(new ModelProperties(), entryMapper, auditMapper);

        assertEquals("stat-v1.physical-v2", registry.modelVersion("stat-v1"));
        assertEquals("walk-forward-2026q2", registry.trainingWindow("stat-v1"));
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
                .artifactUri("s3://models/stat-v1.physical-v2.onnx")
                .artifactSha256("sha256-stat-v1")
                .reason("scorecard-pass")
                .operator("mlops")
                .createdAt(now)
                .build()));

        ModelVersionRegistry registry = new ModelVersionRegistry(new ModelProperties(), entryMapper, auditMapper);

        ModelVersionRegistry.PhysicalRegistrySnapshot snapshot = registry.physicalRegistrySnapshot(10);

        assertTrue(snapshot.physicalRegistryEnabled());
        assertTrue(snapshot.ready());
        assertEquals("PASS", snapshot.status());
        assertEquals(2, snapshot.entries().size());
        assertEquals(1, snapshot.audits().size());
        assertTrue(snapshot.reasons().isEmpty());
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
        ModelVersionRegistry registry = new ModelVersionRegistry(new ModelProperties(), entryMapper, auditMapper);

        ModelVersionRegistry.PhysicalModelRegistryEntry registered = registry.registerModelArtifact(
                new ModelVersionRegistry.ModelRegistryRegistration(
                        "canary",
                        "dl-v1",
                        "dl-v1.real-20260430",
                        "technical-1m-v2",
                        "2026-04-01..2026-04-30",
                        "crypto-api-service/src/main/resources/models/signal_model.onnx",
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
    void shouldRegisterActiveArtifactAndRetirePreviousActivePeer() {
        ModelRegistryEntryMapper entryMapper = mock(ModelRegistryEntryMapper.class);
        ModelRegistryAuditMapper auditMapper = mock(ModelRegistryAuditMapper.class);
        LocalDateTime now = LocalDateTime.now();
        ModelRegistryEntryEntity previous = registryEntry("canary", "dl-v1", "dl-v1.old", "ACTIVE", now);
        previous.setId(10L);
        when(entryMapper.selectOne(any())).thenReturn(null);
        when(entryMapper.selectList(any())).thenReturn(List.of(previous));
        ModelVersionRegistry registry = new ModelVersionRegistry(new ModelProperties(), entryMapper, auditMapper);

        ModelVersionRegistry.PhysicalModelRegistryEntry registered = registry.registerModelArtifact(
                new ModelVersionRegistry.ModelRegistryRegistration(
                        "canary",
                        "dl-v1",
                        "dl-v1.hotfix-20260501",
                        "technical-1m-v2",
                        "2026-04-01..2026-04-30",
                        "crypto-api-service/src/main/resources/models/signal_model.onnx",
                        "sha256-hotfix",
                        "clickhouse://crypto_analytics/ads_feature_snapshot_1m+dws_kline_1m",
                        "{\"hitRate\":0.64}",
                        "ACTIVE",
                        "mlops",
                        "emergency promotion"));

        var entryCaptor = forClass(ModelRegistryEntryEntity.class);
        var auditCaptor = forClass(ModelRegistryAudit.class);
        verify(entryMapper).updateById(entryCaptor.capture());
        verify(entryMapper).insert(any(ModelRegistryEntryEntity.class));
        verify(auditMapper, times(2)).insert(auditCaptor.capture());
        assertEquals("ACTIVE", registered.status());
        assertEquals("RETIRED", entryCaptor.getValue().getStatus());
        assertTrue(auditCaptor.getAllValues().stream().anyMatch(audit -> "RETIRED".equals(audit.getChangeType())));
        assertTrue(auditCaptor.getAllValues().stream().anyMatch(audit -> "REGISTERED".equals(audit.getChangeType())));
    }

    @Test
    void shouldApprovePhysicalModelArtifactAndPersistOperatorAudit() {
        ModelRegistryEntryMapper entryMapper = mock(ModelRegistryEntryMapper.class);
        ModelRegistryAuditMapper auditMapper = mock(ModelRegistryAuditMapper.class);
        ModelRegistryEntryEntity trained = registryEntry(
                "canary", "dl-v1", "dl-v1.real-20260430", "TRAINED", LocalDateTime.now());
        when(entryMapper.selectList(any())).thenReturn(List.of(trained));
        ModelVersionRegistry registry = new ModelVersionRegistry(new ModelProperties(), entryMapper, auditMapper);

        ModelVersionRegistry.ModelRegistryTransitionResult result = registry.approveModelArtifact(
                new ModelVersionRegistry.ModelRegistryTransitionRequest(
                        "canary",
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
        assertEquals("mlops-reviewer", entryCaptor.getValue().getRegisteredBy());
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

    private ModelRegistryEntryEntity registryEntry(String role, String modelName, String version, String status, LocalDateTime now) {
        return ModelRegistryEntryEntity.builder()
                .role(role)
                .modelName(modelName)
                .modelVersion(version)
                .featureVersion("technical-1m-v2")
                .trainingWindow("walk-forward-2026q2")
                .artifactUri("s3://models/" + version + ".onnx")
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
