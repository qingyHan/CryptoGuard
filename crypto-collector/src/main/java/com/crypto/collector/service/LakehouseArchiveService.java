package com.crypto.collector.service;

import com.crypto.collector.config.LakehouseProperties;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.JsonUtil;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.BufferedWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Lakehouse ODS/DWD落地服务（文件归档）
 */
@Slf4j
@Service
public class LakehouseArchiveService {

    private final LakehouseProperties properties;
    private final Object lifecycleMonitor = new Object();
    private BlockingQueue<ArchiveRecord> queue;
    private volatile boolean running = false;
    private Thread worker;
    private volatile Counter droppedRecordsCounter;
    private volatile Counter recoveryRecordsCounter;
    private volatile Counter flushFailureCounter;

    private final WriterState odsWriter = new WriterState();
    private final WriterState dwdWriter = new WriterState();

    public LakehouseArchiveService(LakehouseProperties properties) {
        this.properties = properties;
    }

    @Autowired(required = false)
    public void setMeterRegistry(MeterRegistry meterRegistry) {
        if (meterRegistry != null) {
            droppedRecordsCounter = Counter.builder("collector.lakehouse.archive.dropped")
                    .description("Lakehouse records rejected by the in-memory archive writer")
                    .tag("format", "jsonl")
                    .register(meterRegistry);
            flushFailureCounter = Counter.builder("collector.lakehouse.archive.flush.failures")
                    .description("Lakehouse archive write or flush failures")
                    .tag("format", "jsonl")
                    .register(meterRegistry);
            recoveryRecordsCounter = Counter.builder("collector.lakehouse.archive.recovery.writes")
                    .description("Lakehouse records persisted to the local recovery queue")
                    .tag("format", "jsonl")
                    .register(meterRegistry);
        }
    }

    @PostConstruct
    public void init() {
        if (!properties.isEnabled()) {
            log.info("Lakehouse archive disabled");
            return;
        }
        queue = new ArrayBlockingQueue<>(properties.getBufferSize());
        running = true;
        worker = new Thread(this::runLoop);
        worker.setName("Lakehouse-Archive-Writer");
        worker.setDaemon(true);
        worker.start();
        log.info("Lakehouse archive enabled: odsPath={}, dwdPath={}", properties.getOdsPath(), properties.getDwdPath());
    }

    public void append(TradeEvent event, String rawJson) {
        if (!properties.isEnabled() || event == null || rawJson == null) {
            return;
        }
        event.ensureCanonicalMetadata();
        String dwdJson = JsonUtil.toJson(event);
        ArchiveRecord record = new ArchiveRecord(event.getEventTime(), rawJson, dwdJson);
        synchronized (lifecycleMonitor) {
            if (!running || queue == null) {
                recover(record, "writer_not_running");
                return;
            }
            if (!queue.offer(record)) {
                recover(record, "queue_full");
            }
        }
    }

    private void runLoop() {
        while (running || (queue != null && !queue.isEmpty())) {
            ArchiveRecord record = null;
            try {
                record = queue.poll(1, TimeUnit.SECONDS);
                if (record == null) {
                    flushIfNeeded(true);
                    continue;
                }
                String date = formatDate(record.eventTimeMs());
                String hour = formatHour(record.eventTimeMs());
                Path odsPath = buildPath(properties.getOdsPath(), date, hour);
                Path dwdPath = buildPath(properties.getDwdPath(), date, hour);
                writeLine(odsWriter, odsPath, record.rawJson());
                writeLine(dwdWriter, dwdPath, record.dwdJson());
                flushIfNeeded(false);
            } catch (InterruptedException e) {
                if (running) {
                    log.warn("Lakehouse archive worker interrupted unexpectedly");
                }
            } catch (Exception e) {
                increment(flushFailureCounter);
                log.warn("Lakehouse archive write/flush failed", e);
                if (record != null) {
                    recover(record, "write_or_flush_failed");
                }
            }
        }
        closeWriters();
    }

    private void writeLine(WriterState state, Path path, String line) throws Exception {
        if (state.writer == null || state.currentPath == null || !state.currentPath.equals(path)) {
            state.close();
            Path parent = path.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            state.writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            state.currentPath = path;
        }
        state.writer.write(line);
        state.writer.newLine();
        state.pending++;
    }

    private void flushIfNeeded(boolean idle) {
        long now = System.currentTimeMillis();
        long interval = properties.getFlushIntervalMs();
        if (odsWriter.shouldFlush(now, interval, idle)) {
            odsWriter.flush();
        }
        if (dwdWriter.shouldFlush(now, interval, idle)) {
            dwdWriter.flush();
        }
    }

    private void closeWriters() {
        odsWriter.close();
        dwdWriter.close();
    }

    private Path buildPath(String basePath, String date, String hour) {
        String folder = "date=" + date;
        String file = "part-" + hour + ".jsonl";
        return Path.of(basePath, folder, file);
    }

    private String formatDate(Long eventTimeMs) {
        LocalDateTime dt = toDateTime(eventTimeMs);
        return dt.toLocalDate().toString();
    }

    private String formatHour(Long eventTimeMs) {
        LocalDateTime dt = toDateTime(eventTimeMs);
        return String.format("%02d", dt.getHour());
    }

    private LocalDateTime toDateTime(Long ts) {
        if (ts == null || ts <= 0) {
            return DateTimeUtil.nowUtc();
        }
        return DateTimeUtil.timestampToUtcDateTime(ts);
    }

    @PreDestroy
    public void shutdown() {
        Thread activeWorker;
        synchronized (lifecycleMonitor) {
            running = false;
            activeWorker = worker;
        }
        if (activeWorker == null) {
            return;
        }
        // 不打断写线程：Windows NIO/Parquet 在通道写入期间响应 interrupt 会产生残缺文件。
        // poll 最多等待 1 秒，随后线程会观察 running=false 并主动排空队列。
        try {
            activeWorker.join(Math.max(1, properties.getShutdownTimeoutMs()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("Interrupted while waiting for Lakehouse archive shutdown");
        }
        if (activeWorker.isAlive()) {
            log.error("Lakehouse archive shutdown timed out with {} queued records",
                    queue == null ? 0 : queue.size());
        }
    }

    boolean isWorkerAlive() {
        return worker != null && worker.isAlive();
    }

    private static void increment(Counter counter) {
        if (counter != null) {
            counter.increment();
        }
    }

    private void recover(ArchiveRecord record, String reason) {
        try {
            LakehouseDlqWriter.append(properties, "jsonl", reason, record.eventTimeMs(), Map.of(
                    "raw", record.rawJson(),
                    "dwd", record.dwdJson()));
            increment(recoveryRecordsCounter);
            log.warn("Lakehouse archive record persisted to recovery queue: reason={}", reason);
        } catch (Exception recoveryError) {
            increment(droppedRecordsCounter);
            log.error("Lakehouse archive recovery write failed; record was lost: reason={}",
                    reason, recoveryError);
        }
    }

    private static class WriterState {
        private BufferedWriter writer;
        private Path currentPath;
        private int pending = 0;
        private long lastFlush = System.currentTimeMillis();

        boolean shouldFlush(long now, long intervalMs, boolean idle) {
            if (writer == null) {
                return false;
            }
            if (pending >= 200) {
                return true;
            }
            if (idle && pending > 0 && (now - lastFlush) >= intervalMs) {
                return true;
            }
            return pending > 0 && (now - lastFlush) >= intervalMs;
        }

        void flush() {
            try {
                if (writer != null) {
                    writer.flush();
                }
                pending = 0;
                lastFlush = System.currentTimeMillis();
            } catch (java.io.IOException e) {
                log.error("Lakehouse flush失败, 可能丢失{}条数据: {}", pending, e.getMessage());
            }
        }

        void close() {
            try {
                if (writer != null) {
                    writer.flush();
                    writer.close();
                }
            } catch (java.io.IOException e) {
                log.warn("Lakehouse writer关闭失败: {}", e.getMessage());
            } finally {
                writer = null;
                currentPath = null;
                pending = 0;
            }
        }
    }

    private record ArchiveRecord(Long eventTimeMs, String rawJson, String dwdJson) {
    }
}
