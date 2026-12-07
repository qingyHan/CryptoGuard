package com.crypto.cognition.caselib;

import com.crypto.cognition.caselib.model.CaseRecord;
import com.crypto.cognition.caselib.model.CaseOutcome;
import com.crypto.cognition.evidence.model.CaseReader;
import com.crypto.cognition.evidence.model.CaseReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowMapper;

import javax.sql.DataSource;

import java.sql.ResultSet;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 通过真实 JDBC 回调边界验证参数与映射；不反射私有实现维持覆盖率。 */
class PgvectorClientTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PostgresCaseReads reads = new PostgresCaseReads(jdbc, mock(DataSource.class), 2,
            Duration.ofSeconds(5), Duration.ofMillis(200));
    private final PgvectorClient repository = new PgvectorClient(jdbc, reads);
    private final CaseReference reference = new CaseReference(1, "case-1", 2);
    private final CaseReader reader = new CaseReader(1, 7, false);
    private final LocalDateTime at = LocalDateTime.of(2026, 5, 21, 12, 0, 0, 123456789);

    @AfterEach
    void closeReads() {
        reads.close();
    }

    @Test
    void saveBindsTheFullRepresentationAndUtcWallClockWithoutReplacingAnExistingIdentity() {
        double[] vector = new double[30]; vector[0] = 0.12; vector[1] = -0.34;
        var record = CaseRecord.builder().caseId(reference.caseId()).reference(reference).ownerId(7L).symbol("BTC-USDT").triggerTime(at)
                .eventType("ALERT").message("测试事件").featureVector(vector).status("PENDING").build();
        when(jdbc.update(anyString(), any(Object[].class))).thenAnswer(call -> {
            String sql = call.getArgument(0);
            Object[] args = (Object[]) call.getRawArguments()[1];
            assertTrue(sql.contains("ON CONFLICT (case_id) DO NOTHING"));
            assertArrayEquals(new Object[]{reference.caseId(), 1L, 7L, "case-1", 2L, "BTC-USDT",
                    at.truncatedTo(ChronoUnit.MICROS), "ALERT", "测试事件", PgvectorClient.REPRESENTATION_VERSION,
                    PgvectorClient.REPRESENTATION_DIGEST, java.util.Arrays.toString(vector), "PENDING"}, args);
            return 1;
        });
        repository.saveIfAbsent(record);
    }

    @Test
    void saveRejectsInvalidDimensionsAndNonFiniteValuesBeforeStorage() {
        var record = CaseRecord.builder().caseId(reference.caseId()).reference(reference).ownerId(7L).status("PENDING")
                .symbol("BTC-USDT").eventType("ALERT").triggerTime(at).featureVector(new double[2]).build();
        assertThrows(IllegalArgumentException.class, () -> repository.saveIfAbsent(record));
        double[] invalid = new double[30]; invalid[5] = Double.NaN;
        record.setFeatureVector(invalid);
        assertThrows(IllegalArgumentException.class, () -> repository.saveIfAbsent(record));
        verifyNoInteractions(jdbc);
    }

    @Test
    void saveFailureIsNotAnAcceptedOrDuplicateWrite() {
        when(jdbc.update(anyString(), any(Object[].class)))
                .thenThrow(new DataAccessResourceFailureException("synthetic write outage"));
        var record = CaseRecord.builder().caseId(reference.caseId()).reference(reference).ownerId(7L).status("PENDING")
                .symbol("BTC-USDT").eventType("ALERT").triggerTime(at).featureVector(new double[30]).build();
        assertThrows(DataAccessResourceFailureException.class, () -> repository.saveIfAbsent(record));
    }

    @Test
    void storedAnchorIsReadInUtcAndItsAbsenceDiffersFromFailure() throws Exception {
        ResultSet row = mock(ResultSet.class);
        stubReference(row);
        when(row.getString("symbol")).thenReturn("BTC-USDT");
        when(row.getObject("trigger_time", LocalDateTime.class)).thenReturn(at);
        when(row.getBoolean("representation_ready")).thenReturn(true);
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<com.crypto.cognition.caselib.model.CaseAnchor>>any(),
                any(Object[].class))).thenAnswer(call -> {
            RowMapper<?> mapper = call.getArgument(1);
            return List.of(mapper.mapRow(row, 0));
        });
        var anchor = repository.findAnchor(reference).orElseThrow();
        assertEquals(reference, anchor.reference());
        assertEquals(7L, anchor.ownerId());
        assertEquals(at, anchor.triggerTime());
        assertEquals("BTC-USDT", anchor.symbol());
        assertTrue(anchor.representationReady());
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<com.crypto.cognition.caselib.model.CaseAnchor>>any(),
                any(Object[].class))).thenReturn(List.of());
        assertTrue(repository.findAnchor(reference).isEmpty());
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<com.crypto.cognition.caselib.model.CaseAnchor>>any(),
                any(Object[].class))).thenThrow(new DataAccessResourceFailureException("synthetic read outage"));
        assertThrows(DataAccessResourceFailureException.class, () -> repository.findAnchor(reference));
    }

    @Test
    void recallUsesTheStoredVectorAndCurrentVersionsWithOneBoundedQuery() throws Exception {
        ResultSet rows = mock(ResultSet.class);
        when(rows.next()).thenReturn(true, false);
        when(rows.getString("case_id")).thenReturn(null);
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<ResultSetExtractor<Optional<List<CaseRecord>>>>any(),
                any(Object[].class))).thenAnswer(call -> {
            String sql = call.getArgument(0);
            Object[] args = (Object[]) call.getRawArguments()[2];
            assertTrue(sql.contains("LEFT JOIN LATERAL"));
            assertTrue(sql.contains("candidate.event_id = anchor.event_id"));
            assertTrue(sql.contains("candidate.representation_vector <-> anchor.representation_vector"));
            assertArrayEquals(new Object[]{PgvectorClient.OUTCOME_VERSION, PgvectorClient.REPRESENTATION_VERSION,
                    PgvectorClient.REPRESENTATION_DIGEST, 7L, false, 100, reference.caseId(), PgvectorClient.REPRESENTATION_VERSION,
                    PgvectorClient.REPRESENTATION_DIGEST, 1L, "case-1", 2L, 7L, false}, args);
            ResultSetExtractor<?> mapper = call.getArgument(1);
            return mapper.extractData(rows);
        });
        assertEquals(Optional.of(List.of()), repository.findSimilarForCase(reference, reader, Integer.MAX_VALUE));
    }

    @Test
    void recallDistinguishesMissingAnchorAndDatabaseFailure() throws Exception {
        ResultSet rows = mock(ResultSet.class);
        when(rows.next()).thenReturn(false);
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<ResultSetExtractor<Optional<List<CaseRecord>>>>any(),
                any(Object[].class))).thenAnswer(call -> {
            ResultSetExtractor<?> extractor = call.getArgument(1);
            return extractor.extractData(rows);
        });
        assertTrue(repository.findSimilarForCase(new CaseReference(1, "missing", 1), reader, 5).isEmpty());
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<ResultSetExtractor<Optional<List<CaseRecord>>>>any(),
                any(Object[].class))).thenThrow(new DataAccessResourceFailureException("synthetic recall outage"));
        assertThrows(DataAccessResourceFailureException.class, () -> repository.findSimilarForCase(reference, reader, 5));
    }

    @Test
    void pendingQueryMapsNullableOutcomesAndMeasuredZeroThroughTheRealRowMapper() throws Exception {
        ResultSet row = mock(ResultSet.class);
        when(row.getString("case_id")).thenReturn(reference.caseId());
        stubReference(row);
        when(row.getString("symbol")).thenReturn("BTC-USDT");
        when(row.getString("status")).thenReturn("WAITING_DATA");
        when(row.getObject("trigger_time", LocalDateTime.class)).thenReturn(at);
        when(row.getObject("created_at", LocalDateTime.class)).thenReturn(at);
        when(row.getObject("updated_at", LocalDateTime.class)).thenReturn(at.plusMinutes(1));
        when(row.getDouble("post_return_30m")).thenReturn(0d);
        when(row.getDouble("post_return_2h")).thenReturn(0.045d);
        when(row.getDouble("max_drawdown_30m")).thenReturn(0d);
        when(row.getDouble("max_drawdown_2h")).thenReturn(0.012d);
        when(row.wasNull()).thenReturn(true, false, false, false);
        when(row.getDouble("similarity")).thenReturn(0.925d);
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<CaseRecord>>any(), eq(at.truncatedTo(ChronoUnit.MICROS))))
                .thenAnswer(call -> {
                    RowMapper<CaseRecord> mapper = call.getArgument(1);
                    return List.of(mapper.mapRow(row, 0));
                });
        var record = repository.findPendingCases(at).getFirst();
        assertEquals(reference.caseId(), record.getCaseId());
        assertEquals(reference, record.getReference());
        assertEquals(7L, record.getOwnerId());
        assertEquals("BTC-USDT", record.getSymbol());
        assertEquals(at, record.getTriggerTime());
        assertEquals(at, record.getCreatedAt());
        assertEquals(at.plusMinutes(1), record.getUpdatedAt());
        assertNull(record.getPostReturn30m());
        assertEquals(0.045d, record.getPostReturn2h());
        assertEquals(0d, record.getMaxDrawdown30m());
        assertEquals(0.012d, record.getMaxDrawdown2h());
        assertEquals("WAITING_DATA", record.getStatus());
        assertEquals(0.925d, record.getSimilarity());
    }

    @Test
    void completedOutcomeUsesCurrentVersionAndIncompleteOutcomeClearsIt() {
        when(jdbc.update(anyString(), any(Object[].class))).thenAnswer(call -> {
            Object[] args = (Object[]) call.getRawArguments()[1];
            Object[] expected = args[0] instanceof Double
                    ? new Object[]{0.02, 0.03, 0.01, 0.01, PgvectorClient.OUTCOME_VERSION,
                            at.plusHours(2).truncatedTo(ChronoUnit.MICROS), "case-1"}
                    : new Object[]{"WAITING_DATA", "窗口不完整", "case-1"};
            assertArrayEquals(expected, args);
            return 1;
        });
        assertTrue(repository.completeOutcome("case-1", new CaseOutcome(0.02, 0.03, 0.01, 0.01, at.plusHours(2))));
        assertTrue(repository.updateStatus("case-1", "WAITING_DATA", "窗口不完整"));
    }

    @Test
    void incompleteOrNonFiniteOutcomesCannotBeSubmittedAsCompleted() {
        assertThrows(IllegalArgumentException.class, () -> new CaseOutcome(Double.NaN, 0, 0, 0, at));
        assertThrows(IllegalArgumentException.class, () -> new CaseOutcome(0, 0, 0, Double.POSITIVE_INFINITY, at));
        assertThrows(IllegalArgumentException.class, () -> new CaseOutcome(0, 0, 0, 0, null));
        assertThrows(IllegalArgumentException.class, () -> repository.completeOutcome("case-1", null));
        assertThrows(IllegalArgumentException.class, () -> repository.updateStatus("case-1", "COMPLETED", null));
        assertThrows(IllegalArgumentException.class, () -> repository.updateStatus("case-1", null, null));
        verifyNoInteractions(jdbc);
    }

    @Test
    void pendingReadAndOutcomeWriteFailuresPropagateWhileZeroUpdatedRowsRemainANoOp() {
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<CaseRecord>>any(), any(Object[].class)))
                .thenThrow(new DataAccessResourceFailureException("synthetic pending outage"));
        assertThrows(DataAccessResourceFailureException.class, () -> repository.findPendingCases(at));
        when(jdbc.update(anyString(), any(Object[].class)))
                .thenThrow(new DataAccessResourceFailureException("synthetic outcome outage"));
        assertThrows(DataAccessResourceFailureException.class,
                () -> repository.completeOutcome("case-1", new CaseOutcome(0.1, 0.2, 0d, 0d, at)));
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(0);
        assertFalse(repository.updateStatus("case-1", "WAITING_DATA", "等待数据"));
    }

    private void stubReference(ResultSet row) throws Exception {
        when(row.getLong("tenant_id")).thenReturn(reference.tenantId());
        when(row.getString("event_id")).thenReturn(reference.eventId());
        when(row.getLong("event_revision")).thenReturn(reference.eventRevision());
        when(row.getObject("owner_id", Long.class)).thenReturn(7L);
    }
}
