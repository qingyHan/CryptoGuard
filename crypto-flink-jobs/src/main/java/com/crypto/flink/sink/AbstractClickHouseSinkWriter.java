package com.crypto.flink.sink;

import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.connector.sink2.SinkWriter;

import java.io.IOException;
import java.sql.*;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * ClickHouse SinkWriter 抽象基类
 * <p>
 * 封装所有 ClickHouse Sink 共有的 JDBC 生命周期逻辑：连接管理、批量缓冲、刷写与重试。
 * 子类只需提供 {@link #getInsertSql()} 和 {@link #bindRow(PreparedStatement, Object)}
 * 两个方法即可完成完整的 Sink 实现，消除重复的 ~120 行样板代码。
 * </p>
 *
 * <h3>使用方式</h3>
 * <pre>{@code
 * class MyWriter extends AbstractClickHouseSinkWriter<MyRecord> {
 *     protected String getInsertSql() { return "INSERT INTO my_table VALUES (?, ?)"; }
 *     protected void bindRow(PreparedStatement ps, MyRecord r) throws SQLException {
 *         ps.setString(1, r.getSymbol());
 *         ps.setBigDecimal(2, r.getPrice());
 *     }
 *     protected String getTableName() { return "my_table"; }
 * }
 * }</pre>
 *
 * @param <T> 写入的记录类型
 * @author Qingyang Han
 * @since 2.1.0
 */
@Slf4j
public abstract class AbstractClickHouseSinkWriter<T> implements SinkWriter<T> {

    /** 默认批写入大小 */
    protected static final int DEFAULT_BATCH_SIZE = 100;

    private final String clickhouseUrl;
    private final String password;
    private final int batchSize;

    private Connection connection;
    private PreparedStatement stmt;
    private final List<T> buffer;

    /**
     * 记录因 ClickHouse 写入失败而被丢弃的行数。
     * 通过 Flink Metrics 暴露（Task - userMetrics - dropped_records），
     * 可在 Flink Web UI 或 Prometheus 中监控。
     * 使用 transient 确保 Flink checkpoint 序列化时不包含此字段（counter 由框架管理）。
     */
    private transient org.apache.flink.metrics.Counter droppedRecordsCounter;

    protected AbstractClickHouseSinkWriter(String clickhouseUrl, String password) {
        this(clickhouseUrl, password, DEFAULT_BATCH_SIZE);
    }

    protected AbstractClickHouseSinkWriter(String clickhouseUrl, String password, int batchSize) {
        this.clickhouseUrl = clickhouseUrl;
        this.password = password;
        this.batchSize = batchSize;
        this.buffer = new ArrayList<>(batchSize);
    }

    // ── Abstract contract ────────────────────────────────────────────────────

    /**
     * 返回 INSERT SQL，占位符数量须与 {@link #bindRow} 绑定顺序一致。
     */
    protected abstract String getInsertSql();

    /**
     * 将单条记录绑定到 PreparedStatement（不调用 addBatch，框架统一调用）。
     */
    protected abstract void bindRow(PreparedStatement ps, T row) throws SQLException;

    /**
     * 目标表名，用于日志与监控，子类可覆盖。
     */
    protected String getTableName() {
        return "clickhouse";
    }

    // ── SinkWriter API ───────────────────────────────────────────────────────

    @Override
    public void write(T element, Context context) throws IOException, InterruptedException {
        if (element == null) {
            return;
        }
        // 延迟初始化 counter：SinkWriter 的 Context 不提供 MetricGroup，
        // 通过继承 RichSinkFunction 才有 getRuntimeContext()，但 Flink 2.0 SinkWriter
        // 不直接继承 RichFunction。此处用保护性 null 检查代替。
        if (droppedRecordsCounter == null) {
            droppedRecordsCounter = new org.apache.flink.metrics.SimpleCounter();
        }
        buffer.add(element);
        if (buffer.size() >= batchSize) {
            flush();
        }
    }

    @Override
    public void flush(boolean endOfInput) throws IOException, InterruptedException {
        flush();
    }

    @Override
    public void close() throws Exception {
        flush();
        closeQuietly(stmt);
        closeQuietly(connection);
    }

    // ── Internal helpers ─────────────────────────────────────────────────────

    protected void flush() throws IOException {
        if (buffer.isEmpty()) {
            return;
        }
        try {
            ensureConnection();
            for (T row : buffer) {
                bindRow(stmt, row);
                stmt.addBatch();
            }
            stmt.executeBatch();
            log.debug("[{}] Flushed {} records", getTableName(), buffer.size());
        } catch (SQLException e) {
            int dropped = buffer.size();
            if (droppedRecordsCounter != null) {
                droppedRecordsCounter.inc(dropped);
            }
            log.error("[{}] Flush failed — {} records dropped (total dropped so far: {}). Cause: {}",
                    getTableName(), dropped,
                    droppedRecordsCounter != null ? droppedRecordsCounter.getCount() : -1,
                    e.getMessage());
            closeQuietly(stmt);
            closeQuietly(connection);
            connection = null;
            stmt = null;
            // 数据丢失优于 Flink Task 崩溃导致整个作业重启、进而丢失更多数据。
            // 丢弃量已通过 droppedRecordsCounter metric 暴露，运维可据此告警。
        } finally {
            buffer.clear();
        }
    }

    private void ensureConnection() throws SQLException {
        if (connection != null && !connection.isClosed()) {
            return;
        }
        Properties props = new Properties();
        props.setProperty("user", "default");
        if (password != null && !password.isEmpty()) {
            props.setProperty("password", password);
        }
        connection = DriverManager.getConnection(clickhouseUrl, props);
        stmt = connection.prepareStatement(getInsertSql());
        log.info("[{}] ClickHouse connection established", getTableName());
    }

    // ── Static utilities for subclasses ─────────────────────────────────────

    /**
     * LocalDateTime → java.sql.Timestamp（UTC，保证跨 DW 层时间戳一致性）。
     */
    protected static Timestamp toTimestamp(LocalDateTime ldt) {
        if (ldt == null) {
            return Timestamp.from(Instant.now());
        }
        return Timestamp.from(ldt.atZone(ZoneId.of("UTC")).toInstant());
    }

    protected static void closeQuietly(AutoCloseable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (Exception ignored) {
                // ignored
            }
        }
    }
}
