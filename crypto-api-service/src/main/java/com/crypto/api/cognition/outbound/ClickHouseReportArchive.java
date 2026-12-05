package com.crypto.api.cognition.outbound;

import com.clickhouse.client.ClickHouseClient;
import com.clickhouse.client.ClickHouseConfig;
import com.clickhouse.client.ClickHouseException;
import com.clickhouse.client.ClickHouseNodeSelector;
import com.clickhouse.client.ClickHouseProtocol;
import com.clickhouse.client.ClickHouseRequest;
import com.clickhouse.client.config.ClickHouseClientOption;
import com.clickhouse.client.http.ClickHouseHttpClient;
import com.clickhouse.client.http.config.ClickHouseHttpOption;
import com.clickhouse.client.http.config.HttpConnectionProvider;
import com.clickhouse.config.ClickHouseOption;
import com.clickhouse.jdbc.ClickHouseDriver;
import com.clickhouse.jdbc.internal.ClickHouseJdbcUrlParser;
import com.crypto.cognition.port.outbound.CognitionRequestBudget;
import com.crypto.cognition.port.outbound.NarrativeReportStore.ArchiveOutcomeUnknown;
import com.crypto.cognition.report.NarrativeReportResult;
import com.crypto.common.utils.DateTimeUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessResourceFailureException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Dedicated transport for budgeted narrative archive writes. */
@Slf4j
public final class ClickHouseReportArchive implements AutoCloseable {
    private static final String INSERT = """
            INSERT INTO cog_narrative_reports
            SETTINGS date_time_input_format='best_effort', async_insert=0
            FORMAT JSONEachRow
            """;
    private static final Map<ClickHouseOption, Serializable> ARCHIVE_OPTIONS = Map.of(
            ClickHouseClientOption.ASYNC, false,
            ClickHouseClientOption.AUTO_DISCOVERY, false,
            ClickHouseClientOption.COMPRESS, false,
            ClickHouseClientOption.DECOMPRESS, false,
            ClickHouseClientOption.RETRY, 0,
            ClickHouseClientOption.FAILOVER, 0,
            ClickHouseClientOption.REPEAT_ON_SESSION_LOCK, false,
            ClickHouseHttpOption.CONNECTION_PROVIDER, HttpConnectionProvider.APACHE_HTTP_CLIENT,
            ClickHouseHttpOption.AHC_RETRY_ON_FAILURE, false);

    private final String url;
    private final String user;
    private final String password;
    private final Map<Attempt, FutureTask<Void>> waiting = new ConcurrentHashMap<>();
    private final ObjectMapper mapper;
    // Monday's daily and weekly runs can overlap. A stalled archive cannot queue more reports.
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS,
            new SynchronousQueue<>(), Thread.ofPlatform().daemon().name("clickhouse-report-archive-", 0).factory());

    public ClickHouseReportArchive(String url, String user, String password, ObjectMapper mapper) {
        this.url = url;
        this.user = user;
        this.password = password;
        this.mapper = mapper.copy();
    }

    private ClickHouseJdbcUrlParser.ConnectionInfo parseConnection() {
        var properties = new Properties();
        // The JDBC parser creates the node selector before this archive's client options are applied.
        properties.setProperty(ClickHouseClientOption.AUTO_DISCOVERY.getKey(), Boolean.FALSE.toString());
        if (user != null) properties.setProperty("user", user);
        if (password != null) properties.setProperty("password", password);
        try {
            return ClickHouseJdbcUrlParser.parse(url, properties);
        } catch (SQLException | IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Invalid ClickHouse report archive configuration");
        }
    }

    public void save(NarrativeReportResult report, CognitionRequestBudget budget) {
        try {
            awaitWrite(report, budget);
        } catch (ArchiveOutcomeUnknown unknown) {
            log.warn("Report archive outcome unknown: reportId={}, tenantId={}", report.getReportId(),
                    report.getReader().tenantId());
            throw unknown;
        }
    }

    private void awaitWrite(NarrativeReportResult report, CognitionRequestBudget budget) {
        var attempt = new Attempt();
        var result = new FutureTask<Void>(() -> write(report, budget, attempt), null);
        waiting.put(attempt, result);
        try {
            budget.requireTime();
            workers.execute(result);
            result.get(budget.remainingNanos(), TimeUnit.NANOSECONDS);
            budget.requireTime();
        } catch (TimeoutException | CancellationException | CognitionRequestBudget.Expired stopped) {
            throw attempt.stop();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw attempt.stop();
        } catch (RejectedExecutionException busy) {
            throw new DataAccessResourceFailureException("ClickHouse report archive has no available worker");
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof RuntimeException runtime) throw runtime;
            if (cause instanceof Error error) throw error;
            throw new IllegalStateException("ClickHouse report archive failed");
        } finally {
            waiting.remove(attempt);
        }
    }

    private void write(NarrativeReportResult report, CognitionRequestBudget budget, Attempt attempt) {
        budget.requireTime();
        String reportId = Objects.requireNonNull(report.getReportId(), "Report archive requires a report ID");
        byte[] row = payload(report);
        var connection = parseConnection();
        var server = connection.getServer();
        if (server.getProtocol() != ClickHouseProtocol.HTTP) {
            throw new IllegalArgumentException("ClickHouse report archive requires an HTTP or HTTPS JDBC URL");
        }
        long remainingNanos = budget.remainingNanos();
        int remainingMillis = (int) Math.min(Integer.MAX_VALUE, Math.ceilDiv(remainingNanos, 1_000_000L));
        var options = new HashMap<>(ARCHIVE_OPTIONS);
        options.put(ClickHouseClientOption.CONNECTION_TIMEOUT, cappedTimeout(remainingMillis, server.getConfig().getConnectionTimeout()));
        options.put(ClickHouseClientOption.SOCKET_TIMEOUT, cappedTimeout(remainingMillis, server.getConfig().getSocketTimeout()));
        var clientOptions = new HashMap<>(ClickHouseDriver.toClientOptions(connection.getProperties()));
        clientOptions.putAll(options);
        var config = new ClickHouseConfig(clientOptions, connection.getDefaultCredentials(),
                ClickHouseNodeSelector.of(ClickHouseProtocol.HTTP), null);
        var client = new ArchiveClient(config);
        try (var owner = new ClientOwner(client)) {
            var request = client.write(server).options(options)
                    .set(ClickHouseHttpOption.WAIT_END_OF_QUERY.getKey(), 1)
                    .query(INSERT, reportId).data(new ByteArrayInputStream(row));
            client.prepareTransport(request);
            attempt.begin(owner, budget);
            budget.requireTime();
            try (var response = request.executeAndWait()) {
                // Only the complete reply for this synchronous one-row INSERT attests to its outcome.
                var summary = response.getSummary();
                if (response.getInputStream().read() != -1 || !reportId.equals(summary.getQueryId())
                        || summary.getWrittenRows() != 1) {
                    throw new ArchiveOutcomeUnknown();
                }
                attempt.acknowledge();
            } catch (ClickHouseException | IOException | RuntimeException failure) {
                if (!attempt.acknowledged()) throw new ArchiveOutcomeUnknown();
                log.warn("Could not close acknowledged report archive response: errorType={}",
                        failure.getClass().getSimpleName());
            }
        }
    }

    private static int cappedTimeout(int remainingMillis, int configuredMillis) {
        return configuredMillis > 0 ? Math.min(remainingMillis, configuredMillis) : remainingMillis;
    }

    private byte[] payload(NarrativeReportResult report) {
        var row = mapper.createObjectNode();
        row.put("report_id", report.getReportId());
        row.put("tenant_id", report.getReader().tenantId());
        row.put("user_id", report.getReader().userId());
        row.put("tenant_admin", report.getReader().admin() ? 1 : 0);
        row.put("report_type", report.getReportType().name());
        row.put("window_start", DateTimeUtil.formatUtcInstant(report.getWindowStart()));
        row.put("window_end", DateTimeUtil.formatUtcInstant(report.getWindowEnd()));
        row.put("alert_count", report.getAlertCount());
        row.put("truncated", report.isTruncated() ? 1 : 0);
        row.put("aggregation_mode", report.getAggregationMode().name());
        row.put("title", report.getTitle());
        row.put("content", report.getContent());
        row.put("summary", report.getSummary());
        row.put("severity_distribution", report.getSeverityDistributionJson());
        row.put("generated_at", DateTimeUtil.formatUtcInstant(report.getGeneratedAt()));
        try {
            return (mapper.writeValueAsString(row) + "\n").getBytes(StandardCharsets.UTF_8);
        } catch (JsonProcessingException invalid) {
            throw new IllegalArgumentException("Could not serialize the report archive row");
        }
    }

    @Override
    public void close() {
        workers.shutdown();
        waiting.forEach((attempt, result) -> {
            attempt.stop();
            result.cancel(false);
        });
    }

    private static final class Attempt {
        private enum Phase { PREPARING, SENDING, ACKNOWLEDGED, STOPPED_BEFORE_SEND, STOPPED_AFTER_SEND }

        private Phase phase = Phase.PREPARING;
        private ClientOwner owner;

        synchronized void begin(ClientOwner client, CognitionRequestBudget budget) {
            budget.requireTime();
            if (phase != Phase.PREPARING) throw new CognitionRequestBudget.Expired();
            owner = client;
            phase = Phase.SENDING;
        }

        synchronized void acknowledge() {
            if (phase != Phase.SENDING) throw new ArchiveOutcomeUnknown();
            phase = Phase.ACKNOWLEDGED;
        }

        synchronized boolean acknowledged() {
            return phase == Phase.ACKNOWLEDGED;
        }

        synchronized RuntimeException stop() {
            if (phase == Phase.PREPARING) phase = Phase.STOPPED_BEFORE_SEND;
            if (phase == Phase.SENDING) {
                phase = Phase.STOPPED_AFTER_SEND;
                Thread.ofVirtual().name("clickhouse-report-archive-close").start(owner::close);
            }
            return phase == Phase.STOPPED_AFTER_SEND ? new ArchiveOutcomeUnknown() : new CognitionRequestBudget.Expired();
        }
    }

    private static final class ArchiveClient extends ClickHouseHttpClient {
        ArchiveClient(ClickHouseConfig config) {
            init(config);
        }

        void prepareTransport(ClickHouseRequest<?> request) {
            // 0.7.1 creates the HTTP client under a second lock without rechecking close.
            // Create it before publishing the owner, while no SQL can be sent.
            getConnection(request);
        }
    }

    private static final class ClientOwner implements AutoCloseable {
        private final ClickHouseClient client;
        private boolean closed;

        ClientOwner(ClickHouseClient client) {
            this.client = client;
        }

        @Override
        public synchronized void close() {
            // The worker's try-with-resources waits for an in-progress close before releasing its slot.
            if (!closed) {
                closed = true;
                try {
                    client.close();
                } catch (RuntimeException failure) {
                    log.warn("Could not close report archive transport: errorType={}", failure.getClass().getSimpleName());
                }
            }
        }
    }
}
