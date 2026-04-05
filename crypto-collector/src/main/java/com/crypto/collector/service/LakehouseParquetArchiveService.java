package com.crypto.collector.service;

import com.crypto.collector.config.LakehouseProperties;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.entity.v2.TradeEventV2;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericRecord;
import org.apache.hadoop.conf.Configuration;
import org.apache.hadoop.fs.Path;
import org.apache.parquet.avro.AvroParquetWriter;
import org.apache.parquet.hadoop.ParquetWriter;
import org.apache.parquet.hadoop.metadata.CompressionCodecName;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.time.Instant;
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

    private static final Schema PARQUET_SCHEMA = new Schema.Parser().parse("""
            {
              "type":"record",
              "name":"TradeEventV2",
              "namespace":"com.crypto.lakehouse",
              "fields":[
                {"name":"exchange","type":["null","string"],"default":null},
                {"name":"source_symbol","type":["null","string"],"default":null},
                {"name":"std_symbol","type":["null","string"],"default":null},
                {"name":"event_time","type":["null","long"],"default":null},
                {"name":"ingest_time","type":["null","long"],"default":null},
                {"name":"trade_id","type":["null","string"],"default":null},
                {"name":"side","type":["null","string"],"default":null},
                {"name":"price","type":["null","double"],"default":null},
                {"name":"qty","type":["null","double"],"default":null},
                {"name":"quote_qty","type":["null","double"],"default":null},
                {"name":"latency_ms","type":["null","long"],"default":null},
                {"name":"dq_score","type":["null","double"],"default":null},
                {"name":"raw_ref","type":["null","string"],"default":null}
              ]
            }
            """);

    private final LakehouseProperties properties;
    private BlockingQueue<TradeEventV2> queue;
    private volatile boolean running = false;
    private Thread worker;

    public LakehouseParquetArchiveService(LakehouseProperties properties) {
        this.properties = properties;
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
        TradeEventV2 normalized = toV2(event);
        if (!queue.offer(normalized)) {
            log.warn("Lakehouse parquet queue full, dropping record");
        }
    }

    private void runLoop() {
        List<TradeEventV2> batch = new ArrayList<>();
        long lastFlush = System.currentTimeMillis();
        long flushInterval = properties.getParquetFlushIntervalMs();
        int batchSize = Math.max(100, properties.getParquetBatchSize());

        while (running || (queue != null && !queue.isEmpty())) {
            try {
                TradeEventV2 record = queue.poll(1, TimeUnit.SECONDS);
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
            } catch (Exception e) {
                log.warn("Lakehouse parquet loop error: {}", e.getMessage());
            }
        }

        if (!batch.isEmpty()) {
            flushBatch(batch);
        }
    }

    private void flushBatch(List<TradeEventV2> batch) {
        Map<String, List<TradeEventV2>> partitions = new HashMap<>();
        for (TradeEventV2 record : batch) {
            String date = formatDate(record.getEventTime());
            String hour = formatHour(record.getEventTime());
            String key = date + "/" + hour;
            partitions.computeIfAbsent(key, k -> new ArrayList<>()).add(record);
        }

        for (Map.Entry<String, List<TradeEventV2>> entry : partitions.entrySet()) {
            String[] parts = entry.getKey().split("/");
            String date = parts[0];
            String hour = parts[1];
            java.nio.file.Path path = buildPath(properties.getParquetPath(), date, hour);
            try {
                writeParquet(entry.getValue(), path);
            } catch (Exception e) {
                log.warn("Parquet flush failed: {}", e.getMessage());
            }
        }
    }

    @SuppressWarnings("deprecation")
    private void writeParquet(List<TradeEventV2> records, java.nio.file.Path path) throws Exception {
        if (records == null || records.isEmpty()) {
            return;
        }
        Files.createDirectories(path.getParent());
        Configuration conf = new Configuration();
        Path hadoopPath = new Path(path.toUri());

        try (ParquetWriter<GenericRecord> writer = AvroParquetWriter.<GenericRecord>builder(hadoopPath)
                .withSchema(PARQUET_SCHEMA)
                .withCompressionCodec(CompressionCodecName.SNAPPY)
                .withConf(conf)
                .build()) {
            for (TradeEventV2 record : records) {
                writer.write(toRecord(record));
            }
        }
    }

    private java.nio.file.Path buildPath(String base, String date, String hour) {
        String folder = "date=" + date + "/hour=" + hour;
        String file = "part-" + UUID.randomUUID() + ".parquet";
        return java.nio.file.Path.of(base, folder, file);
    }

    private String formatDate(LocalDateTime time) {
        LocalDateTime dt = time == null ? LocalDateTime.now() : time;
        return dt.toLocalDate().toString();
    }

    private String formatHour(LocalDateTime time) {
        // 使用 UTC 时间保证与 ClickHouse 写入时区一致
        LocalDateTime dt = time == null ? LocalDateTime.now(java.time.ZoneOffset.UTC) : time;
        return String.format("%02d", dt.getHour());
    }

    private GenericRecord toRecord(TradeEventV2 event) {
        GenericRecord record = new GenericData.Record(PARQUET_SCHEMA);
        record.put("exchange", event.getExchange());
        record.put("source_symbol", event.getSourceSymbol());
        record.put("std_symbol", event.getStdSymbol());
        record.put("event_time", toEpochMillis(event.getEventTime()));
        record.put("ingest_time", toEpochMillis(event.getIngestTime()));
        record.put("trade_id", event.getTradeId());
        record.put("side", event.getSide());
        record.put("price", toDouble(event.getPrice()));
        record.put("qty", toDouble(event.getQty()));
        record.put("quote_qty", toDouble(event.getQuoteQty()));
        record.put("latency_ms", event.getLatencyMs() == null ? null : event.getLatencyMs().longValue());
        record.put("dq_score", event.getDqScore() == null ? null : event.getDqScore().doubleValue());
        record.put("raw_ref", event.getRawRef());
        return record;
    }

    /**
     * 将 LocalDateTime（UTC 语义）转换为 epoch millis。
     * <p>假设系统内所有 LocalDateTime 均以 UTC 存储（见 toDateTime() 和 TradeClickHouseSink.toDateTime()）。
     */
    private Long toEpochMillis(LocalDateTime time) {
        if (time == null) {
            return null;
        }
        return time.atZone(java.time.ZoneOffset.UTC).toInstant().toEpochMilli();
    }

    private Double toDouble(BigDecimal value) {
        if (value == null) {
            return null;
        }
        return value.doubleValue();
    }

    private TradeEventV2 toV2(TradeEvent event) {
        LocalDateTime eventTime = toDateTime(event.getEventTime());
        LocalDateTime ingestTime = LocalDateTime.now(java.time.ZoneOffset.UTC);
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

    /**
     * 将 epoch millis 时间戳转换为 UTC LocalDateTime。
     * <p>全系统统一使用 UTC，避免 JVM 时区配置差异导致时间偏移。
     */
    private LocalDateTime toDateTime(Long ts) {
        if (ts == null || ts <= 0) {
            return LocalDateTime.now(java.time.ZoneOffset.UTC);
        }
        return Instant.ofEpochMilli(ts).atZone(java.time.ZoneOffset.UTC).toLocalDateTime();
    }

    @PreDestroy
    public void shutdown() {
        running = false;
        if (worker != null) {
            worker.interrupt();
        }
    }
}
