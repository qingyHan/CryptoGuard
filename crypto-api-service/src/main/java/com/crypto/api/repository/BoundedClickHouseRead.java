package com.crypto.api.repository;

import com.crypto.api.exception.ClickHouseQueryException;
import org.springframework.dao.DataAccessResourceFailureException;

import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 在独立工作线程中限制交互式 ClickHouse 读取的响应时间。 */
final class BoundedClickHouseRead implements AutoCloseable {

    private final ThreadPoolExecutor workers;
    private final long timeoutNanos;

    BoundedClickHouseRead(String threadPrefix, int concurrency, Duration timeout) {
        timeoutNanos = timeout.toNanos();
        workers = new ThreadPoolExecutor(concurrency, concurrency, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(concurrency), Thread.ofPlatform().daemon().name(threadPrefix, 0).factory());
    }

    <T> T query(String operation, Callable<T> read) {
        long started = System.nanoTime();
        FutureTask<T> result = new FutureTask<>(read);
        try {
            workers.execute(result);
        } catch (RejectedExecutionException busy) {
            throw new ClickHouseQueryException(operation,
                    new DataAccessResourceFailureException("ClickHouse interactive read has no available worker", busy));
        }
        try {
            T value = result.get(timeoutNanos - (System.nanoTime() - started), TimeUnit.NANOSECONDS);
            if (System.nanoTime() - started >= timeoutNanos) {
                throw new TimeoutException("ClickHouse interactive read exceeded its response budget");
            }
            return value;
        } catch (InterruptedException interrupted) {
            result.cancel(true);
            workers.remove(result);
            Thread.currentThread().interrupt();
            throw new ClickHouseQueryException(operation, interrupted);
        } catch (TimeoutException timeout) {
            result.cancel(true);
            workers.remove(result);
            throw new ClickHouseQueryException(operation, timeout);
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof ClickHouseQueryException queryFailure) {
                throw queryFailure;
            }
            throw new ClickHouseQueryException(operation, failed.getCause());
        }
    }

    @Override
    public void close() {
        workers.shutdownNow();
    }
}
