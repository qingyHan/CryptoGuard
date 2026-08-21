package com.crypto.collector.service;

import com.crypto.collector.config.LakehouseProperties;
import com.crypto.common.entity.TradeEvent;
import org.apache.avro.Conversions;
import org.apache.avro.LogicalTypes;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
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

        service.append(event());
        service.shutdown();

        assertFalse(service.isWorkerAlive());
        Path parquetFile = firstFile(tempDir.resolve("parquet"),
                path -> path.getFileName().toString().endsWith(".parquet"));
        assertTrue(parquetFile != null && hasCompleteParquetMagic(parquetFile));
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

        assertTrue(containsFile(tempDir.resolve("dlq"),
                path -> read(path).contains("writer_not_running")
                        && read(path).contains("BTC-USDT")));
        assertTrue(containsFile(tempDir.resolve("dlq"),
                path -> path.getFileName().toString().startsWith("jsonl-recovery")));
        assertTrue(containsFile(tempDir.resolve("dlq"),
                path -> path.getFileName().toString().startsWith("parquet-recovery")));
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
        try (var paths = Files.walk(root)) {
            return paths.filter(Files::isRegularFile).anyMatch(predicate);
        }
    }

    private static Path firstFile(Path root, java.util.function.Predicate<Path> predicate) throws Exception {
        try (var paths = Files.walk(root)) {
            return paths.filter(Files::isRegularFile).filter(predicate).findFirst().orElse(null);
        }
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
