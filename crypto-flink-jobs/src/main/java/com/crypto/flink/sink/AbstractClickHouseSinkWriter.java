package com.crypto.flink.sink;

import com.crypto.common.utils.DateTimeUtil;
import com.crypto.flink.config.ClickHouseJdbcUtils;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.connector.sink2.SinkWriter;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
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
    private static final int MAX_MEMORY_PRESSURE_RETRY_ATTEMPTS = 3;
    private static final long MEMORY_PRESSURE_RETRY_BACKOFF_MS = 500L;

    private final String clickhouseUrl;
    private final String password;
    private final int batchSize;

    private Connection connection;
    private PreparedStatement stmt;
    private final List<T> buffer;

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
        SQLException lastFailure = null;
        for (int attempt = 1; attempt <= MAX_MEMORY_PRESSURE_RETRY_ATTEMPTS; attempt++) {
            try {
                ensureConnection();
                for (T row : buffer) {
                    bindRow(stmt, row);
                    stmt.addBatch();
                }
                stmt.executeBatch();
                log.debug("[{}] Flushed {} records", getTableName(), buffer.size());
                buffer.clear();
                return;
            } catch (SQLException e) {
                lastFailure = e;
                resetConnection();
                if (!isRetriableMemoryPressure(e) || attempt >= MAX_MEMORY_PRESSURE_RETRY_ATTEMPTS) {
                    break;
                }
                log.warn("[{}] ClickHouse memory pressure while flushing {} records; retry {}/{} after {}ms: {}",
                        getTableName(),
                        buffer.size(),
                        attempt,
                        MAX_MEMORY_PRESSURE_RETRY_ATTEMPTS - 1,
                        MEMORY_PRESSURE_RETRY_BACKOFF_MS * attempt,
                        e.getMessage());
                sleepBeforeRetry(attempt);
            }
        }
        throw new IOException(String.format(
                "[%s] Flush failed for %d buffered records; failing the sink to preserve recovery semantics",
                getTableName(), buffer.size()), lastFailure);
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
        connection = ClickHouseJdbcUtils.openConnection(clickhouseUrl, props);
        stmt = connection.prepareStatement(getInsertSql());
        log.info("[{}] ClickHouse connection established", getTableName());
    }

    private void resetConnection() {
        closeQuietly(stmt);
        closeQuietly(connection);
        connection = null;
        stmt = null;
    }

    private boolean isRetriableMemoryPressure(SQLException exception) {
        Throwable current = exception;
        while (current != null) {
            String message = current.getMessage();
            if (message != null) {
                String normalized = message.toLowerCase();
                if (normalized.contains("memory_limit_exceeded")
                        || normalized.contains("memory limit exceeded")
                        || normalized.contains("overcommittracker")) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }

    private void sleepBeforeRetry(int attempt) throws IOException {
        try {
            Thread.sleep(MEMORY_PRESSURE_RETRY_BACKOFF_MS * attempt);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while backing off ClickHouse flush retry", interrupted);
        }
    }

    // ── Static utilities for subclasses ─────────────────────────────────────

    /**
     * LocalDateTime → java.sql.Timestamp（UTC，保证跨 DW 层时间戳一致性）。
     */
    protected static Timestamp toTimestamp(LocalDateTime ldt) {
        if (ldt == null) {
            return Timestamp.from(Instant.now());
        }
        return Timestamp.from(DateTimeUtil.utcDateTimeToInstant(ldt));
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
