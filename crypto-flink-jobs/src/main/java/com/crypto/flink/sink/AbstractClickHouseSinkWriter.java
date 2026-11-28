package com.crypto.flink.sink;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

import com.crypto.common.utils.DateTimeUtil;
import com.crypto.flink.config.ClickHouseJdbcUtils;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.connector.sink2.SinkWriter;
import org.apache.flink.api.common.operators.ProcessingTimeService;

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
import java.util.concurrent.ScheduledFuture;

/**
 * ClickHouse SinkWriter 抽象基类
 * <p>
 * 封装所有 ClickHouse Sink 共有的 JDBC 生命周期逻辑：连接管理、批量缓冲、刷写与重试。
 * 子类只需提供 {@link #getInsertSql()} 和 {@link #bindRow(PreparedStatement, Object)}
 * 两个方法即可完成完整的 Sink 实现，消除重复的 ~120 行样板代码。
 * </p>
 *
 * <h3> 语义保证：At-Least-Once</h3>
 * <p>本类未实现 {@code TwoPhaseCommittingSink} / {@code StatefulSink}。
 * Flink checkpoint 与 ClickHouse INSERT 之间存在以下边界：
 * <ul>
 * <li>checkpoint 之前 flush 异常 → 抛 IOException 触发 Flink 恢复（保留未 ack 数据）</li>
 * <li>已 flush 但 broker ack 失败的 batch，重启后会**重复写入**</li>
 * </ul>
 * 因此所有目标表必须使用 {@code ReplacingMergeTree} / {@code AggregatingMergeTree}
 * 并以业务键（事件 id / symbol+ts）做主键去重，否则会出现重复行。
 * 新建 Sink 表时务必校对该约束。</p>
 *
 * <h3>使用方式</h3>
 * <pre>{@code
 * class MyWriter extends AbstractClickHouseSinkWriter<MyRecord> {
 * protected String getInsertSql() { return "INSERT INTO my_table VALUES (?, ?)"; }
 * protected void bindRow(PreparedStatement ps, MyRecord r) throws SQLException {
 * ps.setString(1, r.getSymbol());
 * ps.setBigDecimal(2, r.getPrice());
 * }
 * protected String getTableName() { return "my_table"; }
 * }
 * }</pre>
 *
 * @param <T> 写入的记录类型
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
    private final ProcessingTimeService processingTimeService;
    private final long flushIntervalMs;

    private Connection connection;
    private PreparedStatement stmt;
    private final List<T> buffer;
    private transient ScheduledFuture<?> flushTimer;
    private transient volatile boolean closed;

    protected AbstractClickHouseSinkWriter(String clickhouseUrl, String password) {
        this(clickhouseUrl, password, DEFAULT_BATCH_SIZE);
    }

    @SuppressFBWarnings(value = "CT_CONSTRUCTOR_THROW",
            justification = "可信 sink 扩展点不能封闭继承；校验在获取 JDBC 资源前完成，本类没有终结器")
    protected AbstractClickHouseSinkWriter(String clickhouseUrl, String password, int batchSize) {
        this(clickhouseUrl, password, batchSize, null, 0L);
    }

    @SuppressFBWarnings(value = "CT_CONSTRUCTOR_THROW",
            justification = "可信 sink 扩展点不能封闭继承；校验在获取 JDBC 资源前完成，本类没有终结器")
    protected AbstractClickHouseSinkWriter(String clickhouseUrl, String password, int batchSize,
            ProcessingTimeService processingTimeService, long flushIntervalMs) {
        if (batchSize <= 0) {
            throw new IllegalArgumentException("batchSize must be positive");
        }
        if (processingTimeService != null && flushIntervalMs <= 0L) {
            throw new IllegalArgumentException("flushIntervalMs must be positive when a timer service is configured");
        }
        this.clickhouseUrl = clickhouseUrl;
        this.password = password;
        this.batchSize = batchSize;
        this.processingTimeService = processingTimeService;
        this.flushIntervalMs = flushIntervalMs;
        this.buffer = new ArrayList<>(batchSize);
        registerNextFlushTimer();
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

    /** 成功刷写后的扩展点，监控失败不得破坏已经完成的 ClickHouse 写入。 */
    protected void onPostFlush(int written, long elapsedMs) {
        // 默认无操作
    }

    /**
     * 主表批次成功后执行的可选次级投影。异常必须向上游传播，避免清空缓冲后形成永久投影缺口；
     * 重放仍遵循本类声明的 At-Least-Once 语义。传入列表仅在当前回调期间有效。
     */
    protected void writeSecondaryProjection(List<T> committedRows) {
        // 默认无操作
    }

    // ── SinkWriter API ───────────────────────────────────────────────────────

    @Override
    public synchronized void write(T element, Context context) throws IOException, InterruptedException {
        if (element == null) {
            return;
        }
        buffer.add(element);
        if (buffer.size() >= batchSize) {
            flush();
        }
    }

    @Override
    public synchronized void flush(boolean endOfInput) throws IOException, InterruptedException {
        flush();
    }

    @Override
    public synchronized void close() throws Exception {
        closed = true;
        if (flushTimer != null) {
            flushTimer.cancel(false);
            flushTimer = null;
        }
        Exception flushFailure = null;
        try {
            flush();
        } catch (Exception failure) {
            flushFailure = failure;
        } finally {
            closeQuietly(stmt);
            closeQuietly(connection);
            stmt = null;
            connection = null;
        }
        if (flushFailure != null) {
            throw flushFailure;
        }
    }

    // ── Internal helpers ─────────────────────────────────────────────────────

    protected synchronized void flush() throws IOException {
        if (buffer.isEmpty()) {
            return;
        }
        // 内存压力重试时改为"分批降级"：first attempt 全量；后续 attempt 减半批写入，
        // 避免重复发送同一巨型 batch 触发同一次 memory_limit_exceeded。
        SQLException lastFailure = null;
        int writtenSoFar = 0;
        final int total = buffer.size();
        for (int attempt = 1; attempt <= MAX_MEMORY_PRESSURE_RETRY_ATTEMPTS; attempt++) {
            int chunkSize = (attempt == 1)
                    ? total
                    : Math.max(1, total / (1 << (attempt - 1)));
            try {
                long startedAt = System.currentTimeMillis();
                ensureConnection();
                while (writtenSoFar < total) {
                    int end = Math.min(total, writtenSoFar + chunkSize);
                    List<T> slice = buffer.subList(writtenSoFar, end);
                    for (T row : slice) {
                        bindRow(stmt, row);
                        stmt.addBatch();
                    }
                    stmt.executeBatch();
                    writtenSoFar = end;
                }
                log.debug("[{}] Flushed {} records (attempt={}, chunkSize={})",
                        getTableName(), total, attempt, chunkSize);
                writeSecondaryProjection(List.copyOf(buffer));
                buffer.clear();
                try {
                    onPostFlush(total, Math.max(0L, System.currentTimeMillis() - startedAt));
                } catch (RuntimeException monitoringFailure) {
                    log.warn("[{}] Post-flush monitoring hook failed after {} committed records: {}",
                            getTableName(), total, monitoringFailure.getMessage());
                }
                return;
            } catch (SQLException e) {
                lastFailure = e;
                resetConnection();
                if (!isRetriableMemoryPressure(e) || attempt >= MAX_MEMORY_PRESSURE_RETRY_ATTEMPTS) {
                    break;
                }
                log.warn("[{}] ClickHouse memory pressure while flushing {} records (chunkSize={}); retry {}/{} (next chunkSize={}, backoff={}ms): {}",
                        getTableName(),
                        buffer.size(),
                        chunkSize,
                        attempt,
                        MAX_MEMORY_PRESSURE_RETRY_ATTEMPTS - 1,
                        Math.max(1, buffer.size() / (1 << attempt)),
                        MEMORY_PRESSURE_RETRY_BACKOFF_MS * attempt,
                        e.getMessage());
                sleepBeforeRetry(attempt);
            }
        }
        throw new IOException(String.format(
                "[%s] Flush failed for %d buffered records; failing the sink to preserve recovery semantics",
                getTableName(), buffer.size()), lastFailure);
    }

    private void registerNextFlushTimer() {
        if (processingTimeService == null || closed) {
            return;
        }
        long nextTimestamp = processingTimeService.getCurrentProcessingTime() + flushIntervalMs;
        flushTimer = processingTimeService.registerTimer(nextTimestamp, ignored -> {
            try {
                flush();
            } finally {
                registerNextFlushTimer();
            }
        });
    }

    private void ensureConnection() throws SQLException {
        if (connection != null && !connection.isClosed()) {
            return;
        }
        Properties props = new Properties();
        String clickhouseUser = System.getProperty("clickhouse.user",
                System.getenv().getOrDefault("CLICKHOUSE_USER", "default"));
        props.setProperty("user", clickhouseUser);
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
