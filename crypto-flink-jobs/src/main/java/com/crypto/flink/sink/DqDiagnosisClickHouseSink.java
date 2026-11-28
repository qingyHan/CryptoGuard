package com.crypto.flink.sink;

import com.crypto.flink.model.DqDiagnosisRecord;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.connector.sink2.Sink;
import org.apache.flink.api.connector.sink2.SinkWriter;
import org.apache.flink.api.connector.sink2.WriterInitContext;

import java.io.IOException;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.sql.Types;

/**
 * 数据质量异常诊断结果 ClickHouse Sink。
 * <p>
 * 将 DqDiagnosticJob 计算输出的智能诊断结果及自愈联动处方持久化到 ClickHouse ads_dq_diagnosis 表中。
 * </p>
 *
 */
@Slf4j
public class DqDiagnosisClickHouseSink implements Sink<DqDiagnosisRecord> {

    private static final long serialVersionUID = 1L;
    private static final long FLUSH_INTERVAL_MS = 1_000L;

    private final String clickhouseUrl;
    private final String password;

    public DqDiagnosisClickHouseSink(String clickhouseUrl, String password) {
        this.clickhouseUrl = clickhouseUrl;
        this.password = password;
    }

    @Override
    public SinkWriter<DqDiagnosisRecord> createWriter(WriterInitContext context) throws IOException {
        return new DqDiagnosisSinkWriter(clickhouseUrl, password, context.getProcessingTimeService());
    }

    private static class DqDiagnosisSinkWriter extends AbstractClickHouseSinkWriter<DqDiagnosisRecord> {

        DqDiagnosisSinkWriter(String clickhouseUrl, String password,
                org.apache.flink.api.common.operators.ProcessingTimeService processingTimeService) {
            super(clickhouseUrl, password, DEFAULT_BATCH_SIZE, processingTimeService, FLUSH_INTERVAL_MS);
        }

        @Override
        protected String getInsertSql() {
            return "INSERT INTO ads_dq_diagnosis " +
                    "(event_time, symbol, source, cause, confidence, suggested_action, evidence_refs, auto_executed, created_at, execution_path, degraded_reason) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        }

        @Override
        protected void bindRow(PreparedStatement ps, DqDiagnosisRecord row) throws SQLException {
            ps.setTimestamp(1, toTimestamp(com.crypto.common.utils.DateTimeUtil.timestampToUtcDateTime(row.getEventTime())));
            ps.setString(2, safe(row.getSymbol()));
            ps.setString(3, safe(row.getSource()));
            ps.setString(4, row.getCause());
            if (row.getConfidence() == null) ps.setNull(5, Types.FLOAT);
            else ps.setFloat(5, row.getConfidence());
            ps.setString(6, row.getSuggestedAction());

            // 处理 Array(String) 绑定
            List<String> refs = row.getEvidenceRefs();
            String[] refsArray = refs != null ? refs.toArray(new String[0]) : new String[0];
            java.sql.Array sqlArray = ps.getConnection().createArrayOf("String", refsArray);
            ps.setArray(7, sqlArray);

            ps.setBoolean(8, row.isAutoExecuted());
            ps.setTimestamp(9, toTimestamp(com.crypto.common.utils.DateTimeUtil.timestampToUtcDateTime(row.getCreatedAt())));
            if (row.getExecutionPath() == null) throw new SQLException("诊断记录缺少执行路径");
            ps.setString(10, row.getExecutionPath().name());
            ps.setString(11, safe(row.getDegradedReason()));
        }

        @Override
        protected String getTableName() {
            return "ads_dq_diagnosis";
        }

        private static String safe(String value) {
            return value == null ? "" : value;
        }
    }
}
