package com.crypto.flink.source;

import com.crypto.flink.config.ClickHouseJdbcUtils;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.io.DefaultInputSplitAssigner;
import org.apache.flink.api.common.io.RichInputFormat;
import org.apache.flink.api.common.io.statistics.BaseStatistics;
import org.apache.flink.core.io.GenericInputSplit;
import org.apache.flink.core.io.InputSplitAssigner;
import org.apache.flink.types.Row;

import java.io.IOException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Flink {@link RichInputFormat} that streams rows from ClickHouse via JDBC.
 *
 * <p>Designed for use with {@link org.apache.flink.api.common.RuntimeExecutionMode#BATCH}:
 * the source is BOUNDED — it opens a single JDBC cursor, reads all matching rows
 * one-by-one, and closes the connection when exhausted. This avoids loading the
 * entire result set into memory (the original {@code fromData(list)} approach).
 *
 * <p>Usage:
 * <pre>{@code
 * ClickHouseJdbcInputFormat fmt = ClickHouseJdbcInputFormat.builder()
 *         .url(clickhouseUrl)
 *         .password(clickhousePassword)
 *         .query(query)
 *         .fetchSize(5000)
 *         .build();
 * DataStream<Row> stream = env.createInput(fmt, TypeInformation.of(Row.class))
 *         .name("ClickHouse ODS JDBC Source");
 * }</pre>
 */
@Slf4j
public class ClickHouseJdbcInputFormat extends RichInputFormat<Row, GenericInputSplit> {

    private static final long serialVersionUID = 1L;

    private final String url;
    private final String user;
    private final String password;
    private final String query;
    private final int fetchSize;

    private transient Connection connection;
    private transient Statement statement;
    private transient ResultSet resultSet;
    private transient boolean hasNext;

    private ClickHouseJdbcInputFormat(Builder builder) {
        this.url = builder.url;
        this.user = builder.user;
        this.password = builder.password;
        this.query = builder.query;
        this.fetchSize = builder.fetchSize;
    }

    // ── Lifecycle ─────────────────────────────────────────────────────────────

    @Override
    public void openInputFormat() {
        // Called once before splits are opened — no-op; connection is per split.
    }

    @Override
    public void configure(org.apache.flink.configuration.Configuration parameters) {
        // All config is supplied via the Builder constructor; nothing to read here.
    }

    @Override
    public void closeInputFormat() {
        // No-op; resources released in close().
    }

    @Override
    public void open(GenericInputSplit split) throws IOException {
        try {
            log.info("Opening ClickHouse JDBC source: url={} fetchSize={}", url, fetchSize);
            connection = ClickHouseJdbcUtils.openConnection(url, user, password);
            statement = connection.createStatement();
            statement.setFetchSize(fetchSize);
            resultSet = statement.executeQuery(query);
            hasNext = resultSet.next();
            log.info("ClickHouse JDBC cursor opened, first row available={}", hasNext);
        } catch (SQLException e) {
            throw new IOException("Failed to open ClickHouse JDBC connection: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean reachedEnd() {
        return !hasNext;
    }

    /**
     * 将当前 JDBC 行映射为包含 11 个字段的 Flink {@link Row}：
     * <ol>
     *   <li>symbol (String)</li>
     *   <li>interval (String)</li>
     *   <li>open_time (Timestamp)</li>
     *   <li>close_time (Timestamp)</li>
     *   <li>open (BigDecimal)</li>
     *   <li>high (BigDecimal)</li>
     *   <li>low (BigDecimal)</li>
     *   <li>close (BigDecimal)</li>
     *   <li>volume (BigDecimal)</li>
     *   <li>quote_volume (BigDecimal)</li>
     * </ol>
     */
    @Override
    public Row nextRecord(Row reuse) throws IOException {
        try {
            Row row = Row.of(
                    resultSet.getString(1),       // symbol
                    resultSet.getString(2),       // interval
                    resultSet.getTimestamp(3),    // open_time
                    resultSet.getTimestamp(4),    // close_time
                    resultSet.getBigDecimal(5),   // open
                    resultSet.getBigDecimal(6),   // high
                    resultSet.getBigDecimal(7),   // low
                    resultSet.getBigDecimal(8),   // close
                    resultSet.getBigDecimal(9),   // volume
                    resultSet.getBigDecimal(10),  // quote_volume
                    resultSet.getInt(11)          // 成交笔数
            );
            hasNext = resultSet.next();
            return row;
        } catch (SQLException e) {
            throw new IOException("Failed to read ClickHouse JDBC record: " + e.getMessage(), e);
        }
    }

    @Override
    public void close() throws IOException {
        // Close independently — a failure in one must not prevent the others.
        try {
            if (resultSet != null) resultSet.close();
        } catch (SQLException e) {
            log.warn("Error closing resultSet: {}", e.getMessage());
        }
        try {
            if (statement != null) statement.close();
        } catch (SQLException e) {
            log.warn("Error closing statement: {}", e.getMessage());
        }
        try {
            if (connection != null) connection.close();
        } catch (SQLException e) {
            log.warn("Error closing connection: {}", e.getMessage());
        }
    }

    // ── Split handling (single split — ClickHouse ORDER BY guarantees order) ──

    @Override
    public GenericInputSplit[] createInputSplits(int minNumSplits) {
        // Single split: ClickHouse cannot be range-partitioned easily at this level.
        // Parallelism is set at the Flink job level (default=1 for backfill).
        return new GenericInputSplit[]{new GenericInputSplit(0, 1)};
    }

    @Override
    public InputSplitAssigner getInputSplitAssigner(GenericInputSplit[] inputSplits) {
        return new DefaultInputSplitAssigner(inputSplits);
    }

    @Override
    public BaseStatistics getStatistics(BaseStatistics cachedStatistics) {
        return cachedStatistics;
    }

    // ── Builder ───────────────────────────────────────────────────────────────

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private String url;
        private String user = System.getProperty("clickhouse.user",
                System.getenv().getOrDefault("CLICKHOUSE_USER", "default"));
        private String password = "";
        private String query;
        private int fetchSize = 5_000;

        private Builder() {}

        public Builder url(String url) {
            this.url = url;
            return this;
        }

        public Builder user(String user) {
            this.user = user;
            return this;
        }

        public Builder password(String password) {
            this.password = password;
            return this;
        }

        public Builder query(String query) {
            this.query = query;
            return this;
        }

        public Builder fetchSize(int fetchSize) {
            this.fetchSize = fetchSize;
            return this;
        }

        public ClickHouseJdbcInputFormat build() {
            if (url == null || url.isBlank()) throw new IllegalArgumentException("url must not be blank");
            if (query == null || query.isBlank()) throw new IllegalArgumentException("query must not be blank");
            return new ClickHouseJdbcInputFormat(this);
        }
    }
}
