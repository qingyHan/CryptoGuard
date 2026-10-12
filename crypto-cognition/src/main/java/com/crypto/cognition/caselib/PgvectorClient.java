package com.crypto.cognition.caselib;

import com.crypto.cognition.caselib.model.CaseRecord;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

/**
 * pgvector 向量数据库客户端接口实现类 (PgvectorClient)。
 * <p>
 * 基于 Spring {@link JdbcTemplate} 封装了与 PostgreSQL (含 pgvector 扩展) 的交互逻辑。
 * 规避引入不稳定的第三方向量数据库 ORM 包，直接使用 JDBC 标准占位符配合 SQL 显式类型转换 `?::vector`，
 * 提供超高稳定性、纳秒级解析速度和极低的 JVM 堆开销。
 * </p>
 */
@Slf4j
@Repository
public class PgvectorClient {

    public static final String REPRESENTATION_VERSION = "case-technical-30d-l2-normalized-v2-2026-08";
    public static final String OUTCOME_VERSION = "case-minute-complete-v1";
    public static final String REPRESENTATION_DIGEST = "bbf01139be62fd397d41b27d390c915d2e92ff0c0008513e2620d132968bfdae";

    private final JdbcTemplate jdbcTemplate;

    @Autowired
    public PgvectorClient(@Qualifier("pgJdbcTemplate") JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 判断某案例是否已入库（case_id 为主键）。
     * <p>用于自动索引路径的静默幂等：同一告警"先问 Why 再解决"（或反序）只入库一次，
     * 且不制造重复 INSERT 的错误日志。查询失败按不存在处理（后续 INSERT 仍受主键保护）。</p>
     */
    public boolean exists(String caseId) {
        try {
            Integer count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(1) FROM cog_case_library WHERE case_id = ?", Integer.class, caseId);
            return count != null && count > 0;
        } catch (Exception e) {
            log.warn("查询案例是否已存在失败，按不存在处理: caseId={}, error={}",
                    caseId, e.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * 向 pgvector 案例库中写入一条新的案例快照。
     *
     * @param record 待持久化的案例记录
     * @return 写入是否成功
     */
    public boolean save(CaseRecord record) {
        String sql = "INSERT INTO cog_case_library " +
                "(case_id, symbol, trigger_time, event_type, message, feature_vector, " +
                "representation_version, representation_digest, representation_vector, status, created_at, updated_at) " +
                "VALUES (?, ?, ?, ?, ?, ?::vector, ?, ?, ?::vector, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)";
        
        try {
            String vectorStr = toPgVectorString(record.getFeatureVector());
            int rows = jdbcTemplate.update(sql,
                    record.getCaseId(),
                    record.getSymbol(),
                    DateTimeUtil.toUtcTimestamp(record.getTriggerTime()),
                    record.getEventType(),
                    record.getMessage(),
                    vectorStr,
                    REPRESENTATION_VERSION,
                    REPRESENTATION_DIGEST,
                    vectorStr,
                    record.getStatus()
            );
            log.info("成功持久化案例到 pgvector: caseId={}, symbol={}", record.getCaseId(), record.getSymbol());
            return rows > 0;
        } catch (Exception e) {
            log.error("写入 pgvector 案例库失败: caseId={}, error={}", record.getCaseId(), e.getMessage(), e);
            return false;
        }
    }

    /**
     * 根据输入特征向量，使用同一表征摘要下的 L2 距离召回 Top-K 个已回标案例。
     * 相似度展示为 {@code 1 / (1 + distance)}，只用于排序和解释，不与旧 cosine 分数混用。
     *
     * @param queryVector 30 维查询特征向量
     * @param k           召回数量
     * @return 相似案例实体列表（按相似度降序排列）
     */
    public List<CaseRecord> findSimilar(double[] queryVector, int k) {
        return findSimilar(queryVector, k, null);
    }

    /**
     * 召回已完成案例并排除当前正在索引的事件。
     * 排除条件在 SQL 中执行，即使当前待处理行已先提交，也不会被作为自身相似案例返回。
     */
    public List<CaseRecord> findSimilar(double[] queryVector, int k, String excludeCaseId) {
        int safeK = Math.max(1, Math.min(k, 100));
        String exclusion = excludeCaseId == null || excludeCaseId.isBlank()
                ? "" : " AND case_id <> ?";
        String sql = "SELECT case_id, symbol, trigger_time, event_type, message, " +
                "post_return_30m, post_return_2h, max_drawdown_30m, max_drawdown_2h, " +
                "status, created_at, updated_at, " +
                "1.0 / (1.0 + (representation_vector <-> ?::vector)) AS similarity " +
                "FROM cog_case_library " +
                "WHERE status = 'COMPLETED' AND representation_vector IS NOT NULL " +
                "AND outcome_version = '" + OUTCOME_VERSION + "' " +
                "AND representation_digest = ? " +
                exclusion +
                "ORDER BY representation_vector <-> ?::vector " +
                "LIMIT ?";

        long startTime = System.currentTimeMillis();
        try {
            String vectorStr = toPgVectorString(queryVector);
            Object[] args = exclusion.isEmpty()
                    ? new Object[]{vectorStr, REPRESENTATION_DIGEST, vectorStr, safeK}
                    : new Object[]{vectorStr, REPRESENTATION_DIGEST, excludeCaseId, vectorStr, safeK};
            List<CaseRecord> results = jdbcTemplate.query(sql, new CaseRecordRowMapper(), args);
            long cost = System.currentTimeMillis() - startTime;
            log.info("pgvector L2 距离查询完成: 召回数量={}, 耗时={}ms", results.size(), cost);
            return results;
        } catch (Exception e) {
            // 上层收集器必须区分查询失败与真实的零匹配，不向展示层透传数据库细节。
            throw new IllegalStateException("case_recall_unavailable", e);
        }
    }

    /**
     * 查询指定时间点前仍处于 `PENDING` 状态的案例列表，用于后台定时任务批量回标。
     *
     * @param beforeTime 临界时刻（通常为当前时间减去 2 小时，确保 30min 和 2h 数据窗口均已完整关闭）
     * @return 待回标案例列表
     */
    public List<CaseRecord> findPendingCases(LocalDateTime beforeTime) {
        String sql = "SELECT case_id, symbol, trigger_time, event_type, message, " +
                "post_return_30m, post_return_2h, max_drawdown_30m, max_drawdown_2h, " +
                "status, created_at, updated_at, 1.0 AS similarity " +
                "FROM cog_case_library " +
                "WHERE status IN ('PENDING', 'WAITING_DATA') AND trigger_time <= ? " +
                "ORDER BY trigger_time ASC";
        
        try {
            return jdbcTemplate.query(sql, new CaseRecordRowMapper(), DateTimeUtil.toUtcTimestamp(beforeTime));
        } catch (Exception e) {
            log.error("查询待回标 PENDING 案例列表失败, error={}", e.getMessage(), e);
            return List.of();
        }
    }

    /**
     * 更新案例的回标收益率与回撤数据，并切换状态为 `COMPLETED` 或 `FAILED`。
     *
     * @param caseId         案例 ID
     * @param status         更新后的状态
     * @param return30m      30 分钟实际收益率
     * @param return2h       2 小时实际收益率
     * @param drawdown30m    30 分钟内最大回撤比例
     * @param drawdown2h     2 小时内最大回撤比例
     * @param errorMessage   错误描述（回标失败时提供）
     * @return 更新是否成功
     */
    public boolean updateStatus(String caseId, String status, Double return30m, Double return2h, 
                                Double drawdown30m, Double drawdown2h, String errorMessage) {
        String sql = "UPDATE cog_case_library " +
                "SET status = ?, post_return_30m = ?, post_return_2h = ?, " +
                "max_drawdown_30m = ?, max_drawdown_2h = ?, error_message = ?, updated_at = CURRENT_TIMESTAMP, " +
                "outcome_version = " + ("COMPLETED".equals(status) ? "'" + OUTCOME_VERSION + "'" : "NULL") + " " +
                "WHERE case_id = ?";
        
        try {
            int rows = jdbcTemplate.update(sql, status, return30m, return2h, drawdown30m, drawdown2h, errorMessage, caseId);
            return rows > 0;
        } catch (Exception e) {
            log.error("更新案例回标状态失败: caseId={}, error={}", caseId, e.getMessage(), e);
            return false;
        }
    }

    /**
     * 辅助工具方法：将 double 数组转换为 pgvector 所需的 "[0.12,0.34,...]" 字符串形式。
     */
    private String toPgVectorString(double[] vector) {
        if (vector == null) {
            return "[]";
        }
        return Arrays.toString(vector);
    }

    /**
     * JDBC 结果集映射器 (RowMapper)。
     */
    private static class CaseRecordRowMapper implements RowMapper<CaseRecord> {
        @Override
        public CaseRecord mapRow(ResultSet rs, int rowNum) throws SQLException {
            CaseRecord record = new CaseRecord();
            record.setCaseId(rs.getString("case_id"));
            record.setSymbol(rs.getString("symbol"));
            record.setTriggerTime(com.crypto.common.utils.DateTimeUtil
                    .dateToUtcDateTime(rs.getTimestamp("trigger_time")));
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
            
            Timestamp createdAt = rs.getTimestamp("created_at");
            if (createdAt != null) {
                record.setCreatedAt(createdAt.toLocalDateTime());
            }
            Timestamp updatedAt = rs.getTimestamp("updated_at");
            if (updatedAt != null) {
                record.setUpdatedAt(updatedAt.toLocalDateTime());
            }
            
            record.setSimilarity(rs.getDouble("similarity"));
            return record;
        }
    }
}
