package com.crypto.collector.service;

import com.crypto.collector.config.LakehouseProperties;
import com.crypto.common.entity.TradeEvent;
import org.apache.avro.Conversions;
import org.apache.avro.LogicalTypes;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericRecord;
import org.apache.parquet.avro.AvroParquetReader;
import org.apache.parquet.hadoop.ParquetReader;
import org.apache.parquet.io.LocalInputFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LakehouseArchiveLifecycleTest {

    @TempDir
    Path tempDir;

    @Test
    void jsonArchiveShutdownShouldDrainQueueBeforeClosingWriters() throws Exception {
        LakehouseProperties properties = baseProperties();
        properties.setEnabled(true);
        properties.setOdsPath(tempDir.resolve("ods").toString());
        properties.setDwdPath(tempDir.resolve("dwd").toString());
        LakehouseArchiveService service = new LakehouseArchiveService(properties);
        service.init();

        service.append(event(), "{\"raw\":true}");
        service.shutdown();

        assertFalse(service.isWorkerAlive());
        assertTrue(containsFile(tempDir.resolve("ods"), path -> read(path).contains("\"raw\":true")));
        assertTrue(containsFile(tempDir.resolve("dwd"), path -> read(path).contains("BTC-USDT")));
    }

    @Test
    void parquetArchiveShutdownShouldDrainBufferedBatch() throws Exception {
        LakehouseProperties properties = baseProperties();
        properties.setParquetEnabled(true);
        properties.setParquetPath(tempDir.resolve("parquet").toString());
        LakehouseParquetArchiveService service = new LakehouseParquetArchiveService(properties);
        service.init();

        TradeEvent trade = event();
        service.append(trade);
        service.shutdown();

        assertFalse(service.isWorkerAlive());
        Path parquetFile = firstFile(tempDir.resolve("parquet"),
                path -> path.getFileName().toString().endsWith(".parquet"));
        assertTrue(parquetFile != null && hasCompleteParquetMagic(parquetFile));
        try (ParquetReader<GenericRecord> reader = AvroParquetReader.<GenericRecord>builder(
                new LocalInputFile(parquetFile)).build()) {
            GenericRecord row = reader.read();
            assertNotNull(row);
            assertEquals(trade.getSymbol(), row.get("std_symbol").toString());
            assertEquals(0, trade.getPrice().compareTo(decimal(row, "price")));
            assertEquals(0, trade.getQuantity().compareTo(decimal(row, "qty")));
            assertNull(reader.read());
        }
    }

    @Test
    void canonicalTradeEventAndParquetDecimalShouldBeDeterministicAndLossless() {
        TradeEvent first = event();
        TradeEvent second = event();
        first.ensureCanonicalMetadata();
        second.ensureCanonicalMetadata();
        LakehouseParquetArchiveService service = new LakehouseParquetArchiveService(baseProperties());

        assertTrue(first.getEventId().equals(second.getEventId()));
        assertTrue(first.getIngestTime().equals(second.getIngestTime()));
        assertTrue(TradeEvent.SCHEMA_ID.equals(first.getSchemaVersion()));
        assertTrue(first.getRawRef().equals("event:" + first.getEventId()));

        TradeEvent withoutTradeId = event();
        withoutTradeId.setTradeId(null);
        TradeEvent sameTimestampDifferentTrade = event();
        sameTimestampDifferentTrade.setTradeId(null);
        sameTimestampDifferentTrade.setPrice(new BigDecimal("101.26000000"));
        assertFalse(TradeEvent.stableEventId(withoutTradeId)
                .equals(TradeEvent.stableEventId(sameTimestampDifferentTrade)));
        TradeEvent correctedSourceTrade = event();
        correctedSourceTrade.setPrice(new BigDecimal("101.26000000"));
        assertTrue(first.getEventId().equals(TradeEvent.stableEventId(correctedSourceTrade)));
        TradeEvent scaleOnlyDifference = event();
        scaleOnlyDifference.setTradeId(null);
        scaleOnlyDifference.setPrice(new BigDecimal("101.250"));
        scaleOnlyDifference.setQuantity(new BigDecimal("0.50"));
        assertTrue(TradeEvent.stableEventId(withoutTradeId)
                .equals(TradeEvent.stableEventId(scaleOnlyDifference)));

        GenericRecord record = service.toRecord(first);
        assertTrue(decimal(record, "price").compareTo(new BigDecimal("101.250000000000000000")) == 0);
        assertTrue(decimal(record, "qty").compareTo(new BigDecimal("0.500000000000000000")) == 0);
        assertTrue(decimal(record, "quote_qty").compareTo(new BigDecimal("50.625000000000000000")) == 0);
    }

    @Test
    void stoppedWritersShouldPersistRejectedRecordsToRecoveryQueue() throws Exception {
        LakehouseProperties properties = baseProperties();
        properties.setEnabled(true);
        properties.setParquetEnabled(true);
        properties.setOdsPath(tempDir.resolve("ods-recovery").toString());
        properties.setDwdPath(tempDir.resolve("dwd-recovery").toString());
        properties.setParquetPath(tempDir.resolve("parquet-recovery").toString());
        properties.setDlqPath(tempDir.resolve("dlq").toString());
        LakehouseArchiveService jsonService = new LakehouseArchiveService(properties);
        LakehouseParquetArchiveService parquetService = new LakehouseParquetArchiveService(properties);
        jsonService.init();
        parquetService.init();
        jsonService.shutdown();
        parquetService.shutdown();

        jsonService.append(event(), "{\"late\":true}");
        parquetService.append(event());

        assertTrue(waitUntil(() -> containsFile(tempDir.resolve("dlq"),
                path -> read(path).contains("writer_not_running")
                        && read(path).contains("BTC-USDT")), 2_000));
        assertTrue(waitUntil(() -> containsFile(tempDir.resolve("dlq"),
                path -> path.getFileName().toString().startsWith("jsonl-recovery")), 2_000));
        assertTrue(waitUntil(() -> containsFile(tempDir.resolve("dlq"),
                path -> path.getFileName().toString().startsWith("parquet-recovery")), 2_000));
    }

    @Test
    void recoveryWriterRejectsMissingPayloadBeforeEnqueueing() {
        LakehouseProperties properties = baseProperties();

        assertThrows(IllegalArgumentException.class,
                () -> LakehouseDlqWriter.append(properties, "jsonl", "invalid", null, null));
    }

    @Test
    void recoveryPayloadKeepsRawWhenDwdSerializationIsMissing() throws Exception {
        LakehouseProperties properties = baseProperties();
        properties.setDlqPath(tempDir.resolve("dlq-null-field").toString());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("raw", "{\"raw\":true}");
        payload.put("dwd", null);

        LakehouseDlqWriter.append(properties, "jsonl", "serialization_failure",
                1_766_000_000_000L, payload);
        LakehouseDlqWriter.close(properties, "jsonl", 2_000L);

        assertTrue(waitUntil(() -> containsFile(Path.of(properties.getDlqPath()),
                path -> read(path).contains("{\\\"raw\\\":true}")), 2_000));
    }

    @Test
    void durableRecoveryIsPresentBeforeCallReturns() throws Exception {
        LakehouseProperties properties = baseProperties();
        properties.setDlqPath(tempDir.resolve("dlq-durable").toString());

        new LakehouseArchiveService(properties).persistDurableRecovery(
                "kafka_send_failure", 1_766_000_000_000L, Map.of("eventId", "event-7"));

        assertTrue(containsFile(Path.of(properties.getDlqPath()),
                path -> read(path).contains("kafka_send_failure")
                        && read(path).contains("event-7")));
    }

    private LakehouseProperties baseProperties() {
        LakehouseProperties properties = new LakehouseProperties();
        properties.setBufferSize(10);
        properties.setFlushIntervalMs(10);
        properties.setParquetBatchSize(100);
        properties.setParquetFlushIntervalMs(10);
        properties.setShutdownTimeoutMs(10_000);
        properties.setDlqPath(tempDir.resolve("dlq-default").toString());
        return properties;
    }

    private TradeEvent event() {
        return TradeEvent.builder()
                .sourceExchange("BINANCE")
                .sourceSymbol("BTCUSDT")
                .symbol("BTC-USDT")
                .eventTime(1_766_000_000_000L)
                .tradeTime(1_766_000_000_000L)
                .tradeId(42L)
                .price(new BigDecimal("101.25000000"))
                .quantity(new BigDecimal("0.50000000"))
                .isBuyerMaker(false)
                .dqScore(new BigDecimal("0.99"))
                .build();
    }

    private static String read(Path path) {
        try {
            return Files.readString(path);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static boolean containsFile(Path root, java.util.function.Predicate<Path> predicate) throws Exception {
        if (!Files.exists(root)) {
            return false;
        }
        try (var paths = Files.walk(root)) {
            return paths.filter(Files::isRegularFile).anyMatch(predicate);
        }
    }

    private static Path firstFile(Path root, java.util.function.Predicate<Path> predicate) throws Exception {
        try (var paths = Files.walk(root)) {
            return paths.filter(Files::isRegularFile).filter(predicate).findFirst().orElse(null);
        }
    }

    private static boolean waitUntil(java.util.concurrent.Callable<Boolean> condition, long timeoutMs)
            throws Exception {
        long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.call()) {
                return true;
            }
            Thread.sleep(20L);
        }
        return condition.call();
    }

    private static boolean hasCompleteParquetMagic(Path path) {
        try {
            byte[] bytes = Files.readAllBytes(path);
            byte[] magic = {'P', 'A', 'R', '1'};
            if (bytes.length < magic.length * 2) {
                return false;
            }
            for (int i = 0; i < magic.length; i++) {
                if (bytes[i] != magic[i] || bytes[bytes.length - magic.length + i] != magic[i]) {
                    return false;
                }
            }
            return true;
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static BigDecimal decimal(GenericRecord record, String fieldName) {
        Schema decimalSchema = record.getSchema().getField(fieldName).schema().getTypes().get(1);
        LogicalTypes.Decimal logicalType = (LogicalTypes.Decimal) decimalSchema.getLogicalType();
        ByteBuffer bytes = ((ByteBuffer) record.get(fieldName)).duplicate();
        return new Conversions.DecimalConversion().fromBytes(bytes, decimalSchema, logicalType);
    }
}
