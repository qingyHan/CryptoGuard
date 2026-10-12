package com.crypto.collector.service;

import com.crypto.collector.config.LakehouseProperties;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.DateTimeUtil;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.apache.avro.Schema;
import org.apache.avro.Conversions.DecimalConversion;
import org.apache.avro.LogicalTypes;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericRecord;
import org.apache.hadoop.conf.Configuration;
import org.apache.parquet.avro.AvroParquetWriter;
import org.apache.parquet.hadoop.ParquetWriter;
import org.apache.parquet.hadoop.metadata.CompressionCodecName;
import org.apache.parquet.io.OutputFile;
import org.apache.parquet.io.PositionOutputStream;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Lakehouse Parquet落地服务
 */
@Slf4j
@Service
public class LakehouseParquetArchiveService {

    private static final int DECIMAL_PRECISION = 38;
    private static final int DECIMAL_SCALE = 18;
    private static final DecimalConversion DECIMAL_CONVERSION = new DecimalConversion();

    private static final Schema PARQUET_SCHEMA = new Schema.Parser().parse("""
            {
              "type":"record",
              "name":"TradeEvent",
              "namespace":"com.crypto.lakehouse",
              "fields":[
                {"name":"schema_version","type":"string"},
                {"name":"event_id","type":"string"},
                {"name":"exchange","type":["null","string"],"default":null},
                {"name":"source_symbol","type":["null","string"],"default":null},
                {"name":"std_symbol","type":["null","string"],"default":null},
                {"name":"event_time","type":["null","long"],"default":null},
                {"name":"ingest_time","type":["null","long"],"default":null},
                {"name":"trade_id","type":["null","string"],"default":null},
                {"name":"side","type":["null","string"],"default":null},
                {"name":"price","type":["null",{"type":"bytes","logicalType":"decimal","precision":38,"scale":18}],"default":null},
                {"name":"qty","type":["null",{"type":"bytes","logicalType":"decimal","precision":38,"scale":18}],"default":null},
                {"name":"quote_qty","type":["null",{"type":"bytes","logicalType":"decimal","precision":38,"scale":18}],"default":null},
                {"name":"latency_ms","type":["null","long"],"default":null},
                {"name":"dq_score","type":["null",{"type":"bytes","logicalType":"decimal","precision":38,"scale":18}],"default":null},
                {"name":"raw_ref","type":["null","string"],"default":null}
              ]
            }
            """);

    private final LakehouseProperties properties;
    private final Object lifecycleMonitor = new Object();
    private BlockingQueue<TradeEvent> queue;
    private volatile boolean running = false;
    private Thread worker;
    private volatile Counter droppedRecordsCounter;
    private volatile Counter recoveryRecordsCounter;
    private volatile Counter flushFailureCounter;

    public LakehouseParquetArchiveService(LakehouseProperties properties) {
        this.properties = properties;
    }

    @Autowired(required = false)
    public void setMeterRegistry(MeterRegistry meterRegistry) {
        if (meterRegistry != null) {
            droppedRecordsCounter = Counter.builder("collector.lakehouse.archive.dropped")
                    .description("Lakehouse records rejected by the in-memory archive writer")
                    .tag("format", "parquet")
                    .register(meterRegistry);
            flushFailureCounter = Counter.builder("collector.lakehouse.archive.flush.failures")
                    .description("Lakehouse partition flush failures")
                    .tag("format", "parquet")
                    .register(meterRegistry);
            recoveryRecordsCounter = Counter.builder("collector.lakehouse.archive.recovery.writes")
                    .description("Lakehouse records persisted to the local recovery queue")
                    .tag("format", "parquet")
                    .register(meterRegistry);
        }
    }

    @PostConstruct
    public void init() {
        if (!properties.isParquetEnabled()) {
            log.info("Lakehouse parquet archive disabled");
            return;
        }
        queue = new ArrayBlockingQueue<>(Math.max(100, properties.getParquetBatchSize() * 2));
        running = true;
        worker = new Thread(this::runLoop);
        worker.setName("Lakehouse-Parquet-Writer");
        worker.setDaemon(true);
        worker.start();
        log.info("Lakehouse parquet archive enabled: path={}", properties.getParquetPath());
    }

    public void append(TradeEvent event) {
        if (!properties.isParquetEnabled() || event == null) {
            return;
        }
        event.ensureCanonicalMetadata();
        synchronized (lifecycleMonitor) {
            if (!running || queue == null) {
                recover(event, "writer_not_running");
                return;
            }
            if (!queue.offer(event)) {
                recover(event, "queue_full");
            }
        }
    }

    private void runLoop() {
        List<TradeEvent> batch = new ArrayList<>();
        long lastFlush = System.currentTimeMillis();
        long flushInterval = properties.getParquetFlushIntervalMs();
        int batchSize = Math.max(100, properties.getParquetBatchSize());

        while (running || (queue != null && !queue.isEmpty())) {
            try {
                TradeEvent record = queue.poll(1, TimeUnit.SECONDS);
                if (record != null) {
                    batch.add(record);
                }

                long now = System.currentTimeMillis();
                boolean timeFlush = (now - lastFlush) >= flushInterval;
                boolean sizeFlush = batch.size() >= batchSize;
                if ((timeFlush || sizeFlush) && !batch.isEmpty()) {
                    flushBatch(batch);
                    batch.clear();
                    lastFlush = now;
                }
            } catch (InterruptedException e) {
                if (running) {
                    log.warn("Lakehouse parquet worker interrupted unexpectedly");
                }
            } catch (Exception e) {
                log.warn("Lakehouse parquet loop error: {}", e.getMessage());
            }
        }

        if (!batch.isEmpty()) {
            flushBatch(batch);
        }
    }

    private void flushBatch(List<TradeEvent> batch) {
        Map<String, List<TradeEvent>> partitions = new HashMap<>();
        for (TradeEvent record : batch) {
            String date = formatDate(record.getEventTime());
            String hour = formatHour(record.getEventTime());
            String key = date + "/" + hour;
            partitions.computeIfAbsent(key, k -> new ArrayList<>()).add(record);
        }

        for (Map.Entry<String, List<TradeEvent>> entry : partitions.entrySet()) {
            String[] parts = entry.getKey().split("/");
            String date = parts[0];
            String hour = parts[1];
            java.nio.file.Path path = buildPath(properties.getParquetPath(), date, hour);
            flushPartition(entry.getValue(), path, date, hour);
        }
    }

    /**
     * 失败批次按二分法隔离坏记录；单条记录失败后进入恢复队列，不再无限重试整个批次。
     */
    private void flushPartition(List<TradeEvent> records, java.nio.file.Path path, String date, String hour) {
        try {
            writeParquet(records, path);
            return;
        } catch (Exception error) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException cleanupError) {
                error.addSuppressed(cleanupError);
            }
            increment(flushFailureCounter);
            if (records.size() == 1) {
                recover(records.getFirst(), "parquet_write_failed");
                log.warn("Parquet record redirected to recovery queue: date={}, hour={}", date, hour, error);
                return;
            }
            int midpoint = records.size() / 2;
            flushPartition(new ArrayList<>(records.subList(0, midpoint)), buildPath(properties.getParquetPath(), date, hour), date, hour);
            flushPartition(new ArrayList<>(records.subList(midpoint, records.size())), buildPath(properties.getParquetPath(), date, hour), date, hour);
        }
    }

    @SuppressWarnings("deprecation")
    private void writeParquet(List<TradeEvent> records, java.nio.file.Path path) throws Exception {
        if (records == null || records.isEmpty()) {
            return;
        }
        java.nio.file.Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Configuration conf = new Configuration();

        try (ParquetWriter<GenericRecord> writer = AvroParquetWriter.<GenericRecord>builder(
                new NioOutputFile(path))
                .withSchema(PARQUET_SCHEMA)
                .withCompressionCodec(CompressionCodecName.SNAPPY)
                .withConf(conf)
                .build()) {
            for (TradeEvent record : records) {
                writer.write(toRecord(record));
            }
        }
    }

    private java.nio.file.Path buildPath(String base, String date, String hour) {
        String folder = "date=" + date + "/hour=" + hour;
        String file = "part-" + UUID.randomUUID() + ".parquet";
        return java.nio.file.Path.of(base, folder, file);
    }

    private String formatDate(Long time) {
        LocalDateTime dt = time == null || time <= 0L
                ? DateTimeUtil.nowUtc()
                : DateTimeUtil.timestampToUtcDateTime(time);
        return dt.toLocalDate().toString();
    }

    private String formatHour(Long time) {
        LocalDateTime dt = time == null || time <= 0L
                ? DateTimeUtil.nowUtc()
                : DateTimeUtil.timestampToUtcDateTime(time);
        return String.format("%02d", dt.getHour());
    }

    GenericRecord toRecord(TradeEvent event) {
        GenericRecord record = new GenericData.Record(PARQUET_SCHEMA);
        record.put("schema_version", event.getSchemaVersion());
        record.put("event_id", event.getEventId());
        record.put("exchange", event.getSourceExchange());
        record.put("source_symbol", event.getSourceSymbol());
        record.put("std_symbol", event.getSymbol());
        record.put("event_time", event.getEventTime());
        record.put("ingest_time", event.getIngestTime());
        record.put("trade_id", event.getTradeId() == null ? null : event.getTradeId().toString());
        record.put("side", event.getSide());
        record.put("price", toDecimal("price", event.getPrice()));
        record.put("qty", toDecimal("qty", event.getQuantity()));
        record.put("quote_qty", toDecimal("quote_qty", event.getQuoteQuantity()));
        record.put("latency_ms", event.getLatencyMs() == null ? null : event.getLatencyMs().longValue());
        record.put("dq_score", toDecimal("dq_score", event.getDqScore()));
        record.put("raw_ref", event.getRawRef());
        return record;
    }

    private java.nio.ByteBuffer toDecimal(String fieldName, BigDecimal value) {
        if (value == null) {
            return null;
        }
        BigDecimal scaled = value.setScale(DECIMAL_SCALE, RoundingMode.HALF_UP);
        if (scaled.precision() > DECIMAL_PRECISION) {
            throw new IllegalArgumentException(fieldName + " exceeds decimal(38,18)");
        }
        Schema decimalSchema = PARQUET_SCHEMA.getField(fieldName).schema().getTypes().get(1);
        LogicalTypes.Decimal decimalType = (LogicalTypes.Decimal) decimalSchema.getLogicalType();
        return DECIMAL_CONVERSION.toBytes(scaled, decimalSchema, decimalType);
    }

    @PreDestroy
    public void shutdown() {
        Thread activeWorker;
        synchronized (lifecycleMonitor) {
            running = false;
            activeWorker = worker;
        }
        if (activeWorker == null) {
            LakehouseDlqWriter.close(properties, "parquet", properties.getShutdownTimeoutMs());
            return;
        }
        // 不打断正在写文件的线程；poll 最多等待 1 秒后会观察 running=false 并排空队列。
        try {
            activeWorker.join(Math.max(1, properties.getShutdownTimeoutMs()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("Interrupted while waiting for Lakehouse parquet shutdown");
        }
        if (activeWorker.isAlive()) {
            log.error("Lakehouse parquet shutdown timed out with {} queued records",
                    queue == null ? 0 : queue.size());
        }
        LakehouseDlqWriter.close(properties, "parquet", properties.getShutdownTimeoutMs());
    }

    boolean isWorkerAlive() {
        return worker != null && worker.isAlive();
    }

    private static void increment(Counter counter) {
        if (counter != null) {
            counter.increment();
        }
    }

    private void recover(TradeEvent record, String reason) {
        try {
            LakehouseDlqWriter.append(properties, "parquet", reason,
                    record.getEventTime(), record);
            increment(recoveryRecordsCounter);
            log.warn("Lakehouse Parquet 记录已写入本地恢复日志：reason={}", reason);
        } catch (Exception recoveryError) {
            increment(droppedRecordsCounter);
            log.error("Lakehouse parquet recovery write failed; record was lost: reason={}",
                    reason, recoveryError);
        }
    }

    /**
     * Parquet 1.14 的 LocalOutputFile 在部分 JDK/Windows 组合中会被重复关闭，第二次 flush
     * 触发 ClosedChannelException。该适配器只使用 java.nio，并保证 close/flush 幂等，因而
     * 同时适用于 Windows、macOS 与 Linux 的本地归档目录。
     */
    private record NioOutputFile(java.nio.file.Path path) implements OutputFile {

        @Override
        public PositionOutputStream create(long blockSizeHint) throws IOException {
            return stream(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        }

        @Override
        public PositionOutputStream createOrOverwrite(long blockSizeHint) throws IOException {
            return stream(StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE);
        }

        @Override
        public boolean supportsBlockSize() {
            return false;
        }

        @Override
        public long defaultBlockSize() {
            return 0;
        }

        private PositionOutputStream stream(StandardOpenOption... options) throws IOException {
            return new IdempotentPositionOutputStream(Files.newOutputStream(path, options));
        }
    }

    private static final class IdempotentPositionOutputStream extends PositionOutputStream {
        private final OutputStream delegate;
        private long position;
        private boolean closed;

        private IdempotentPositionOutputStream(OutputStream delegate) {
            this.delegate = delegate;
        }

        @Override
        public long getPos() {
            return position;
        }

        @Override
        public void write(int value) throws IOException {
            delegate.write(value);
            position++;
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            delegate.write(bytes, offset, length);
            position += length;
        }

        @Override
        public void flush() throws IOException {
            if (!closed) {
                delegate.flush();
            }
        }

        @Override
        public void close() throws IOException {
            if (!closed) {
                closed = true;
                delegate.close();
            }
        }
    }
}
