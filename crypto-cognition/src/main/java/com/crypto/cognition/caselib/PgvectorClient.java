package com.crypto.cognition.caselib;

import com.crypto.cognition.caselib.model.CaseAnchor;
import com.crypto.cognition.caselib.model.CaseRecord;
import com.crypto.cognition.caselib.model.CaseOutcome;
import com.crypto.cognition.evidence.model.CaseReader;
import com.crypto.cognition.evidence.model.CaseReference;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** 原始告警案例的 JDBC 边界；锚点与候选均继承原告警的租户及所有者可见性。 */
@Repository
public class PgvectorClient {

    public static final String REPRESENTATION_VERSION = "case-technical-30d-l2-normalized-v2-2026-08";
    public static final String OUTCOME_VERSION = "case-minute-closed-30-120-v2";
    public static final String REPRESENTATION_DIGEST = "bbf01139be62fd397d41b27d390c915d2e92ff0c0008513e2620d132968bfdae";
    private static final Set<String> NON_COMPLETED_STATUSES = Set.of("WAITING_DATA", "DATA_UNAVAILABLE", "FAILED");

    private final JdbcTemplate jdbcTemplate;
    private final PostgresCaseReads reads;

    @Autowired
    public PgvectorClient(@Qualifier("pgJdbcTemplate") JdbcTemplate jdbcTemplate, PostgresCaseReads reads) {
        this.jdbcTemplate = jdbcTemplate;
        this.reads = reads;
    }

    public Optional<CaseAnchor> findAnchor(CaseReference reference) {
        String sql = "SELECT tenant_id, owner_id, event_id, event_revision, symbol, trigger_time, event_type, message, "
                + "(representation_version = ? AND representation_digest = ? "
                + "AND representation_vector IS NOT NULL) AS representation_ready "
                + "FROM cog_case_library WHERE case_id = ?";
        return reads.query(() -> jdbcTemplate.query(sql, (rs, rowNum) -> new CaseAnchor(referenceOf(rs), rs.getObject("owner_id", Long.class),
                rs.getString("symbol"), rs.getObject("trigger_time", LocalDateTime.class), rs.getString("event_type"),
                rs.getString("message"), rs.getBoolean("representation_ready")),
                REPRESENTATION_VERSION, REPRESENTATION_DIGEST, reference.caseId()).stream().findFirst());
    }

    /** 原子认领事件身份；并发重复不会改写已保存向量，异常必须传播。 */
    public void saveIfAbsent(CaseRecord record) {
        CaseReference reference = record.getReference();
        if (reference == null || !reference.caseId().equals(record.getCaseId())
                || record.getOwnerId() != null && record.getOwnerId() <= 0 || !"PENDING".equals(record.getStatus())) {
            throw new IllegalArgumentException("case_pending_fact_required");
        }
        double[] vector = record.getFeatureVector();
        if (vector == null || vector.length != 30 || Arrays.stream(vector).anyMatch(value -> !Double.isFinite(value))) {
            throw new IllegalArgumentException("Case representation must contain 30 finite values");
        }
        String vectorText = Arrays.toString(vector);
        String sql = "INSERT INTO cog_case_library "
                + "(case_id, tenant_id, owner_id, event_id, event_revision, symbol, trigger_time, event_type, message, "
                + "representation_version, representation_digest, representation_vector, status, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::vector, ?, "
                + "(CURRENT_TIMESTAMP AT TIME ZONE 'UTC'), (CURRENT_TIMESTAMP AT TIME ZONE 'UTC')) "
                + "ON CONFLICT (case_id) DO NOTHING";
        // PostgreSQL TIMESTAMP 不含时区；直接绑定 UTC 墙钟值，不经 JVM 时区解释 Timestamp。
        jdbcTemplate.update(sql, record.getCaseId(), reference.tenantId(), record.getOwnerId(),
                reference.eventId(), reference.eventRevision(), record.getSymbol(),
                record.getTriggerTime().truncatedTo(ChronoUnit.MICROS), record.getEventType(), record.getMessage(),
                REPRESENTATION_VERSION, REPRESENTATION_DIGEST, vectorText, record.getStatus());
    }

    /** 同一条语句读取已保存的锚点及其匹配；Optional.empty 表示锚点缺失或无资格。 */
    public Optional<List<CaseRecord>> findSimilarForCase(CaseReference reference, CaseReader reader, int k) {
        if (reference.tenantId() != reader.tenantId()) throw new IllegalArgumentException("case_reader_scope_mismatch");
        String sql = "SELECT matches.* FROM cog_case_library anchor LEFT JOIN LATERAL ("
                + "SELECT candidate.case_id, candidate.tenant_id, candidate.owner_id, candidate.event_id, candidate.event_revision, "
                + "candidate.symbol, candidate.trigger_time, candidate.event_type, candidate.message, "
                + "candidate.post_return_30m, candidate.post_return_2h, candidate.max_drawdown_30m, candidate.max_drawdown_2h, "
                + "candidate.status, candidate.created_at, candidate.updated_at, candidate.outcome_window_end, "
                + "candidate.outcome_available_at, anchor.trigger_time AS knowledge_cutoff, "
                + "1.0 / (1.0 + (candidate.representation_vector <-> anchor.representation_vector)) AS similarity "
                + "FROM cog_case_library candidate WHERE candidate.status = 'COMPLETED' AND candidate.outcome_version = ? "
                + "AND candidate.representation_version = ? AND candidate.representation_digest = ? "
                + "AND candidate.representation_vector IS NOT NULL "
                + "AND candidate.tenant_id = anchor.tenant_id "
                + "AND candidate.trigger_time < anchor.trigger_time "
                + "AND candidate.created_at <= anchor.trigger_time "
                + "AND candidate.outcome_window_end <= anchor.trigger_time "
                + "AND candidate.outcome_available_at <= anchor.trigger_time "
                + "AND (candidate.owner_id IS NULL OR candidate.owner_id = ? OR ?) "
                + "AND NOT (candidate.tenant_id = anchor.tenant_id AND candidate.event_id = anchor.event_id) "
                + "ORDER BY candidate.representation_vector <-> anchor.representation_vector, candidate.case_id LIMIT ?"
                + ") matches ON true WHERE anchor.case_id = ? AND anchor.representation_version = ? "
                + "AND anchor.representation_digest = ? AND anchor.representation_vector IS NOT NULL "
                + "AND anchor.tenant_id = ? AND anchor.event_id = ? AND anchor.event_revision = ? "
                + "AND (anchor.owner_id IS NULL OR anchor.owner_id = ? OR ?)";
        return reads.query(() -> jdbcTemplate.query(sql, (org.springframework.jdbc.core.ResultSetExtractor<Optional<List<CaseRecord>>>) rs -> {
            if (!rs.next()) return Optional.empty();
            List<CaseRecord> records = new ArrayList<>();
            CaseRecordRowMapper mapper = new CaseRecordRowMapper();
            do {
                if (rs.getString("case_id") != null) records.add(mapper.mapRow(rs, records.size()));
            } while (rs.next());
            return Optional.of(List.copyOf(records));
        }, OUTCOME_VERSION, REPRESENTATION_VERSION, REPRESENTATION_DIGEST, reader.userId(), reader.admin(), Math.max(1, Math.min(k, 100)),
                reference.caseId(), REPRESENTATION_VERSION, REPRESENTATION_DIGEST, reader.tenantId(),
                reference.eventId(), reference.eventRevision(), reader.userId(), reader.admin()));
    }

    /**
     * 查询指定时间点前仍处于 `PENDING` 状态的案例列表，用于后台定时任务批量回标。
     *
     * @param beforeTime 临界时刻（通常为当前时间减去 2 小时，确保 30min 和 2h 数据窗口均已完整关闭）
     * @return 待回标案例列表
     */
    public List<CaseRecord> findPendingCases(LocalDateTime beforeTime) {
        String sql = "SELECT case_id, tenant_id, owner_id, event_id, event_revision, symbol, trigger_time, event_type, message, " +
                "post_return_30m, post_return_2h, max_drawdown_30m, max_drawdown_2h, " +
                "status, created_at, updated_at, outcome_window_end, outcome_available_at, " +
                "CAST(NULL AS timestamp) AS knowledge_cutoff, 1.0 AS similarity " +
                "FROM cog_case_library " +
                "WHERE status IN ('PENDING', 'WAITING_DATA') AND trigger_time <= ? " +
                "ORDER BY trigger_time ASC";
        
        return jdbcTemplate.query(sql, new CaseRecordRowMapper(), beforeTime.truncatedTo(ChronoUnit.MICROS));
    }

    /** 只有完整计算结果才能提交完成；窗口终点与首次记录后验的数据库时间一同保存。 */
    public boolean completeOutcome(String caseId, CaseOutcome outcome) {
        if (outcome == null) throw new IllegalArgumentException("case_outcome_required");
        String sql = "UPDATE cog_case_library SET status = 'COMPLETED', post_return_30m = ?, post_return_2h = ?, "
                + "max_drawdown_30m = ?, max_drawdown_2h = ?, error_message = NULL, outcome_version = ?, "
                + "outcome_window_end = ?, outcome_available_at = (clock_timestamp() AT TIME ZONE 'UTC'), "
                + "updated_at = (clock_timestamp() AT TIME ZONE 'UTC') "
                + "WHERE case_id = ? AND status IN ('PENDING', 'WAITING_DATA')";
        return jdbcTemplate.update(sql, outcome.return30m(), outcome.return2h(), outcome.maxDrawdown30m(),
                outcome.maxDrawdown2h(), OUTCOME_VERSION, outcome.windowEnd().truncatedTo(ChronoUnit.MICROS), caseId) > 0;
    }

    /** 未完成或失败状态不携带后验；终态不接受迟到任务覆盖。 */
    public boolean updateStatus(String caseId, String status, String errorMessage) {
        if (status == null || !NON_COMPLETED_STATUSES.contains(status)) throw new IllegalArgumentException("case_status_invalid");
        String sql = "UPDATE cog_case_library SET status = ?, post_return_30m = NULL, post_return_2h = NULL, "
                + "max_drawdown_30m = NULL, max_drawdown_2h = NULL, error_message = ?, outcome_version = NULL, "
                + "outcome_window_end = NULL, outcome_available_at = NULL, updated_at = (clock_timestamp() AT TIME ZONE 'UTC') "
                + "WHERE case_id = ? AND status IN ('PENDING', 'WAITING_DATA')";
        return jdbcTemplate.update(sql, status, errorMessage, caseId) > 0;
    }

    /**
     * JDBC 结果集映射器 (RowMapper)。
     */
    private static class CaseRecordRowMapper implements RowMapper<CaseRecord> {
        @Override
        public CaseRecord mapRow(ResultSet rs, int rowNum) throws SQLException {
            CaseRecord record = new CaseRecord();
            record.setCaseId(rs.getString("case_id"));
            record.setReference(referenceOf(rs));
            record.setOwnerId(rs.getObject("owner_id", Long.class));
            record.setSymbol(rs.getString("symbol"));
            record.setTriggerTime(rs.getObject("trigger_time", LocalDateTime.class));
            record.setEventType(rs.getString("event_type"));
            record.setMessage(rs.getString("message"));
            
            // 收益与回撤回填指标（允许为 null）
            double r30m = rs.getDouble("post_return_30m");
            record.setPostReturn30m(rs.wasNull() ? null : r30m);
            
            double r2h = rs.getDouble("post_return_2h");
            record.setPostReturn2h(rs.wasNull() ? null : r2h);
            
            double d30m = rs.getDouble("max_drawdown_30m");
            record.setMaxDrawdown30m(rs.wasNull() ? null : d30m);
            
            double d2h = rs.getDouble("max_drawdown_2h");
            record.setMaxDrawdown2h(rs.wasNull() ? null : d2h);

            record.setStatus(rs.getString("status"));
            
            record.setCreatedAt(rs.getObject("created_at", LocalDateTime.class));
            record.setUpdatedAt(rs.getObject("updated_at", LocalDateTime.class));
            record.setOutcomeWindowEnd(rs.getObject("outcome_window_end", LocalDateTime.class));
            record.setOutcomeAvailableAt(rs.getObject("outcome_available_at", LocalDateTime.class));
            record.setKnowledgeCutoff(rs.getObject("knowledge_cutoff", LocalDateTime.class));

            record.setSimilarity(rs.getDouble("similarity"));
            return record;
        }
    }

    private static CaseReference referenceOf(ResultSet rs) throws SQLException {
        return new CaseReference(rs.getLong("tenant_id"), rs.getString("event_id"), rs.getLong("event_revision"));
    }
}
