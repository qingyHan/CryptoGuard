package com.crypto.collector.service;

import com.crypto.collector.config.LakehouseProperties;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.entity.v2.TradeEventV2;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.JsonUtil;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.BufferedWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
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
    private BlockingQueue<ArchiveRecord> queue;
    private volatile boolean running = false;
    private Thread worker;

    private final WriterState odsWriter = new WriterState();
    private final WriterState dwdWriter = new WriterState();

    public LakehouseArchiveService(LakehouseProperties properties) {
        this.properties = properties;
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
        TradeEventV2 normalized = toV2(event);
        String dwdJson = JsonUtil.toJson(normalized);
        ArchiveRecord record = new ArchiveRecord(event.getEventTime(), rawJson, dwdJson);
        if (!queue.offer(record)) {
            log.warn("Lakehouse archive queue full, dropping record");
        }
    }

    private void runLoop() {
        while (running || (queue != null && !queue.isEmpty())) {
            try {
                ArchiveRecord record = queue.poll(1, TimeUnit.SECONDS);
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
            } catch (Exception e) {
                log.warn("Lakehouse archive loop error: {}", e.getMessage());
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

    private TradeEventV2 toV2(TradeEvent event) {
        LocalDateTime eventTime = toDateTime(event.getEventTime());
        LocalDateTime ingestTime = DateTimeUtil.nowUtc();
        return TradeEventV2.builder()
                .exchange(event.getSourceExchange())
                .sourceSymbol(event.getSourceSymbol())
                .stdSymbol(event.getSymbol())
                .eventTime(eventTime)
                .ingestTime(ingestTime)
                .tradeId(event.getTradeId() == null ? null : String.valueOf(event.getTradeId()))
                .side(event.getIsBuyerMaker() != null && event.getIsBuyerMaker() ? "SELL" : "BUY")
                .price(event.getPrice())
                .qty(event.getQuantity())
                .quoteQty(event.calculateAmount())
                .latencyMs(event.getLatencyMs())
                .dqScore(event.getDqScore())
                .rawRef("")
                .build();
    }

    @PreDestroy
    public void shutdown() {
        running = false;
        if (worker != null) {
            worker.interrupt();
        }
        closeWriters();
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
