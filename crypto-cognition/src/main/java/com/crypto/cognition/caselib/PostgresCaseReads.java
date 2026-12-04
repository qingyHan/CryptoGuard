package com.crypto.cognition.caselib;

import com.crypto.cognition.port.outbound.CognitionRequestBudget;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/** 将案例读取的请求期限延伸到连接等待、PostgreSQL 执行和 JDBC 读空闲。 */
public final class PostgresCaseReads implements AutoCloseable {

    private static final String QUERY_CANCELED = "57014";
    private static final String SET_STATEMENT_TIMEOUT = "SELECT set_config('statement_timeout', ?, true)";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final ThreadPoolExecutor workers;
    private final Duration shutdownGrace;
    private final long transportGraceMs;

    public PostgresCaseReads(JdbcTemplate jdbc, DataSource dataSource, int concurrency, Duration shutdownGrace,
                             Duration transportGrace) {
        if (transportGrace.compareTo(Duration.ofMillis(1)) < 0
                || transportGrace.compareTo(Duration.ofMillis(Integer.MAX_VALUE)) >= 0) {
            throw new IllegalArgumentException("案例读取传输清理宽限须在 JDBC 毫秒范围内且至少为 1 ms");
        }
        this.jdbc = jdbc;
        this.shutdownGrace = shutdownGrace;
        this.transportGraceMs = transportGrace.toMillis();
        transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        transaction.setReadOnly(true);
        workers = new ThreadPoolExecutor(concurrency, concurrency, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(concurrency), Thread.ofPlatform().daemon().name("case-postgres-read-", 0).factory());
    }

    <T> T query(Supplier<T> read) {
        CognitionRequestBudget budget = CognitionRequestBudget.current();
        if (budget == null) {
            return read.get();
        }
        var result = new FutureTask<>(() -> budget.run(() -> readInTransaction(budget, read)));
        try {
            workers.execute(result);
        } catch (RejectedExecutionException busy) {
            throw new TransientDataAccessResourceException("PostgreSQL case read capacity exhausted", busy);
        }
        try {
            T value = result.get(budget.remainingNanos(), TimeUnit.NANOSECONDS);
            budget.requireTime();
            return value;
        } catch (TimeoutException | CognitionRequestBudget.Expired expired) {
            // 已执行的语句由 PostgreSQL 自行取消，给 JDBC 留出正常回滚的机会。
            result.cancel(false);
            workers.remove(result);
            throw new CognitionRequestBudget.Expired(expired);
        } catch (InterruptedException interrupted) {
            result.cancel(true);
            workers.remove(result);
            Thread.currentThread().interrupt();
            throw new CognitionRequestBudget.Expired(interrupted);
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof RuntimeException runtimeFailure) {
                throw runtimeFailure;
            }
            if (failed.getCause() instanceof Error fatal) {
                throw fatal;
            }
            throw new IllegalStateException("Unexpected case read failure", failed.getCause());
        }
    }

    private <T> T readInTransaction(CognitionRequestBudget budget, Supplier<T> read) {
        try {
            return transaction.execute(ignored -> {
                jdbc.execute((ConnectionCallback<Void>) connection -> {
                    long remainingMs = Math.ceilDiv(budget.remainingNanos(), TimeUnit.MILLISECONDS.toNanos(1));
                    // 给 PostgreSQL 的取消响应和事务收尾留出传输余量。HTTP 等待仍以原期限为准。
                    int readTimeoutMs = (int) Math.min(Integer.MAX_VALUE, remainingMs + transportGraceMs);
                    int existingTimeoutMs = connection.getNetworkTimeout();
                    if (existingTimeoutMs == 0 || existingTimeoutMs > readTimeoutMs) {
                        // 保留池代理，以便还连接时重置网络超时，事务收尾仍受读空闲超时保护。
                        connection.setNetworkTimeout(Runnable::run, readTimeoutMs);
                    }
                    return null;
                });
                long timeoutMs = Math.clamp(TimeUnit.NANOSECONDS.toMillis(budget.remainingNanos()), 1, Integer.MAX_VALUE);
                jdbc.queryForObject(SET_STATEMENT_TIMEOUT, String.class, timeoutMs + "ms");
                budget.requireTime();
                return read.get();
            });
        } catch (DataAccessException failure) {
            if (failure.getMostSpecificCause() instanceof SQLException sql && QUERY_CANCELED.equals(sql.getSQLState())) {
                throw new CognitionRequestBudget.Expired(failure);
            }
            throw failure;
        }
    }

    @Override
    public void close() {
        workers.shutdown();
        try {
            if (!workers.awaitTermination(shutdownGrace.toNanos(), TimeUnit.NANOSECONDS)) {
                workers.shutdownNow();
            }
        } catch (InterruptedException interrupted) {
            workers.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
