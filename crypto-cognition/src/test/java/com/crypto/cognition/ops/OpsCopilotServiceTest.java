package com.crypto.cognition.ops;

import com.crypto.cognition.diagnostics.CognitionDiagnosisException;
import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder;
import com.crypto.cognition.port.outbound.OpsRuntimeEvidenceProvider;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import java.sql.PreparedStatement;
import java.sql.Connection;
import java.sql.Types;
import java.sql.SQLNonTransientConnectionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OpsCopilotServiceTest {
    private final CognitionSidecarGateway gateway = mock(CognitionSidecarGateway.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final OpsRuntimeEvidenceProvider provider = mock(OpsRuntimeEvidenceProvider.class);
    private final CognitionSidecarOutcomeRecorder recorder = mock(CognitionSidecarOutcomeRecorder.class);
    private final OpsCopilotService service = new OpsCopilotService(gateway, jdbc, provider, recorder, Runnable::run);

    private void observedApi() {
        when(provider.snapshot()).thenReturn(new OpsRuntimeEvidenceProvider.RuntimeEvidence(
                "java-runtime-mxbean", "OBSERVED", 1710000000000L, "api-configured-name", "build-1", "build-time",
                "api-1", "21", "123@api-1", 1709999900000L, 100000L, 96.0, 97.0, 98.0));
    }

    private OpsCopilotService.DiagnosisResult response() {
        return OpsCopilotService.DiagnosisResult.builder().cause("insufficient_runtime_evidence").confidence(0.0f)
                .suggestedAction("COLLECT_EVIDENCE").remediationSteps(List.of("补充目标服务证据"))
                .executionPath("DETERMINISTIC_FALLBACK").degradedReason("LlmUnavailableError").build();
    }

    @Test
    void observedMetricsAndBuildBelongToTheConfiguredService() throws Exception {
        observedApi();
        var response = response().toBuilder().executionPath("SIDECAR").degradedReason(null).build();
        when(gateway.post(any(), any(), any())).thenReturn(response);
        assertSame(response, service.diagnose("api-configured-name", "OOM reported", "stack"));
        var request = request();
        assertEquals(96.0, request.get("cpuUsage"));
        assertEquals(97.0, request.get("physicalMemoryUsage"));
        assertEquals(98.0, request.get("jvmHeapUsage"));
        var evidence = (OpsRuntimeEvidenceProvider.RuntimeEvidence) request.get("runtimeEvidence");
        assertEquals("api-configured-name", evidence.serviceName());
        assertEquals("build-1", evidence.codeVersion());
        var statement = savedStatement();
        verify(statement).setFloat(5, 96.0f);
        verify(statement).setFloat(6, 97.0f);
        verify(statement).setFloat(7, 98.0f);
        verify(recorder).record(CognitionSidecarOutcomeRecorder.Capability.OPS_DIAGNOSE,
                CognitionSidecarOutcomeRecorder.ExecutionPath.SIDECAR, CognitionSidecarOutcomeRecorder.Reason.NONE);
        verify(recorder, never()).recordOpsArchiveDegraded(any());
    }

    @Test
    void foreignTargetCannotInheritApiPressureOrBuildIdentityAndPersistsNullMetrics() throws Exception {
        observedApi();
        var response = response();
        when(gateway.post(any(), any(), any())).thenReturn(response);
        assertSame(response, service.diagnose("kafka", "", ""));
        var request = request();
        assertNull(request.get("cpuUsage"));
        assertNull(request.get("physicalMemoryUsage"));
        assertNull(request.get("jvmHeapUsage"));
        assertEquals(Map.of("provenance", "UNAVAILABLE", "serviceName", "kafka",
                "observerServiceName", "api-configured-name"), request.get("runtimeEvidence"));
        var statement = savedStatement();
        verify(statement).setNull(5, Types.FLOAT);
        verify(statement).setNull(6, Types.FLOAT);
        verify(statement).setNull(7, Types.FLOAT);
        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(statement).setString(eq(8), json.capture());
        assertEquals(request.get("runtimeEvidence"), new com.fasterxml.jackson.databind.ObjectMapper().readValue(json.getValue(), Map.class));
    }

    @Test
    void sidecarFailureCannotGenerateAnIndependentJavaAction() {
        observedApi();
        when(gateway.isEnabled()).thenReturn(true);
        when(gateway.post(any(), any(), any())).thenThrow(new IllegalStateException("synthetic private response"));
        assertEquals(CognitionDiagnosisException.Failure.UNAVAILABLE,
                assertThrows(CognitionDiagnosisException.class, () -> service.diagnose("api-configured-name", "OutOfMemoryError", "")).failure());
        verifyNoInteractions(jdbc);
        verify(recorder).record(CognitionSidecarOutcomeRecorder.Capability.OPS_DIAGNOSE,
                CognitionSidecarOutcomeRecorder.ExecutionPath.FAILED, CognitionSidecarOutcomeRecorder.Reason.CALL_FAILED);
    }

    @Test
    void missingSidecarConfidenceOrInvalidPathIsNotAccepted() {
        observedApi();
        var response = response().toBuilder().confidence(null).executionPath("invented-path").build();
        when(gateway.post(any(), any(), any())).thenReturn(response);
        assertEquals(CognitionDiagnosisException.Failure.INVALID_RESPONSE,
                assertThrows(CognitionDiagnosisException.class, () -> service.diagnose("api-configured-name", "", "")).failure());
        verifyNoInteractions(jdbc);
    }

    @Test
    void emptyTargetIsRejectedBeforeCollectingOrCallingSidecar() {
        assertEquals(CognitionDiagnosisException.Failure.INPUT_REJECTED,
                assertThrows(CognitionDiagnosisException.class, () -> service.diagnose(" ", "", "")).failure());
        verifyNoInteractions(provider, gateway, jdbc);
    }

    @Test
    void asynchronousJdbcWriteFailureDoesNotReclassifyTheReturnedDiagnosis() throws Exception {
        observedApi();
        var response = response().toBuilder().executionPath("SIDECAR").degradedReason(null).build();
        when(gateway.post(any(), any(), any())).thenReturn(response);
        var dataSource = mock(DataSource.class);
        var connection = mock(Connection.class);
        var statement = mock(PreparedStatement.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.getConnection()).thenReturn(connection);
        when(statement.executeUpdate()).thenThrow(new SQLNonTransientConnectionException("synthetic archive failure", "08006"));
        var pending = new AtomicReference<Runnable>();
        var archiving = new OpsCopilotService(gateway, new JdbcTemplate(dataSource), provider, recorder, pending::set);

        assertSame(response, archiving.diagnose("api-configured-name", "", ""));
        verify(recorder, never()).recordOpsArchiveDegraded(any());
        var task = pending.get();
        assertNotNull(task);
        task.run();

        verify(statement).executeUpdate();
        verify(recorder).recordOpsArchiveDegraded(CognitionSidecarOutcomeRecorder.OpsArchiveDegradation.WRITE_FAILED);
        verify(recorder).record(CognitionSidecarOutcomeRecorder.Capability.OPS_DIAGNOSE,
                CognitionSidecarOutcomeRecorder.ExecutionPath.SIDECAR, CognitionSidecarOutcomeRecorder.Reason.NONE);
        verifyNoMoreInteractions(recorder);
    }

    @Test
    void rejectedArchiveExecutorDoesNotReclassifyTheDiagnosisOrAttemptStorage() {
        observedApi();
        var response = response().toBuilder().executionPath("SIDECAR").degradedReason(null).build();
        when(gateway.post(any(), any(), any())).thenReturn(response);
        try (var executor = Executors.newSingleThreadExecutor()) {
            executor.shutdown();
            var rejected = new OpsCopilotService(gateway, jdbc, provider, recorder, executor);
            assertSame(response, rejected.diagnose("api-configured-name", "", ""));
        }
        verifyNoInteractions(jdbc);
        verify(recorder).recordOpsArchiveDegraded(CognitionSidecarOutcomeRecorder.OpsArchiveDegradation.EXECUTOR_REJECTED);
        verify(recorder).record(CognitionSidecarOutcomeRecorder.Capability.OPS_DIAGNOSE,
                CognitionSidecarOutcomeRecorder.ExecutionPath.SIDECAR, CognitionSidecarOutcomeRecorder.Reason.NONE);
        verifyNoMoreInteractions(recorder);
    }

    @Test
    void unavailableArchiveStorageIsReportedWithoutChangingTheDiagnosis() {
        observedApi();
        var response = response().toBuilder().executionPath("SIDECAR").degradedReason(null).build();
        when(gateway.post(any(), any(), any())).thenReturn(response);
        var executor = mock(Executor.class);
        var unavailable = new OpsCopilotService(gateway, null, provider, recorder, executor);

        assertSame(response, unavailable.diagnose("api-configured-name", "", ""));

        verifyNoInteractions(executor, jdbc);
        verify(recorder).recordOpsArchiveDegraded(CognitionSidecarOutcomeRecorder.OpsArchiveDegradation.STORAGE_UNAVAILABLE);
        verify(recorder).record(CognitionSidecarOutcomeRecorder.Capability.OPS_DIAGNOSE,
                CognitionSidecarOutcomeRecorder.ExecutionPath.SIDECAR, CognitionSidecarOutcomeRecorder.Reason.NONE);
        verifyNoMoreInteractions(recorder);
    }

    private Map<?, ?> request() {
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(gateway).post(eq("/api/cognition/ops/diagnose"), captor.capture(), eq(OpsCopilotService.DiagnosisResult.class));
        return (Map<?, ?>) captor.getValue();
    }

    private PreparedStatement savedStatement() throws Exception {
        var setter = ArgumentCaptor.forClass(PreparedStatementSetter.class);
        verify(jdbc).update(contains("runtime_evidence"), setter.capture());
        var statement = mock(PreparedStatement.class);
        var connection = mock(Connection.class);
        when(statement.getConnection()).thenReturn(connection);
        setter.getValue().setValues(statement);
        return statement;
    }

    @Test
    void responseAndAuditKeepTheValidatedRemediationSnapshot() throws Exception {
        var steps = new java.util.ArrayList<>(List.of("补充目标服务证据"));
        var result = response().toBuilder().remediationSteps(steps).build();
        steps.clear();
        assertEquals(List.of("补充目标服务证据"), result.remediationSteps());
        assertThrows(UnsupportedOperationException.class, () -> result.remediationSteps().clear());
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        assertEquals(result, mapper.readValue(mapper.writeValueAsString(result), OpsCopilotService.DiagnosisResult.class));
    }

}
