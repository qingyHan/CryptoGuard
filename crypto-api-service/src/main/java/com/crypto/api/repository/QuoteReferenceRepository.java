package com.crypto.api.repository;

import com.crypto.api.exception.ClickHouseQueryException;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.common.lang.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 隔离展示行情可选的五分钟参考查询。 */
public final class QuoteReferenceRepository implements AutoCloseable {

    private static final String OPERATION = "canonical.kline.openBefore";

    private final HikariDataSource dataSource;
    private final ClickHouseKlineRepository klines;
    private final ThreadPoolExecutor workers;
    private final int timeoutMs;

    public QuoteReferenceRepository(HikariConfig config, int timeoutMs) {
        this.timeoutMs = timeoutMs;
        dataSource = new HikariDataSource(config);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.setQueryTimeout(Math.ceilDiv(timeoutMs, 1_000));
        klines = new ClickHouseKlineRepository(jdbc);
        int concurrency = config.getMaximumPoolSize();
        workers = new ThreadPoolExecutor(concurrency, concurrency, 0, TimeUnit.MILLISECONDS,
                new SynchronousQueue<>(), Thread.ofPlatform().daemon().name("quote-reference-", 0).factory());
    }

    @Nullable
    public BigDecimal findFiveMinuteOpen(String symbol) {
        Future<BigDecimal> query;
        try {
            query = workers.submit(() -> klines.getCanonicalOpenPriceBeforeBatch(List.of(symbol), 5).get(symbol));
        } catch (RejectedExecutionException rejected) {
            throw new ClickHouseQueryException(OPERATION, rejected);
        }
        try {
            return query.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            query.cancel(true);
            Thread.currentThread().interrupt();
            throw new ClickHouseQueryException(OPERATION, interrupted);
        } catch (TimeoutException timeout) {
            query.cancel(true);
            throw new ClickHouseQueryException(OPERATION, timeout);
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof ClickHouseQueryException queryFailure) throw queryFailure;
            throw new IllegalStateException("报价参考读取未按查询约定失败", failed.getCause());
        }
    }

    @Override
    public void close() {
        workers.shutdownNow();
        dataSource.close();
    }
}
