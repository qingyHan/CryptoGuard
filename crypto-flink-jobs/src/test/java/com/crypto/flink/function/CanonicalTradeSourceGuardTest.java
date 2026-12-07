package com.crypto.flink.function;

import com.crypto.common.entity.KlineData;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.lineage.SourcePosition;
import com.crypto.flink.config.CanonicalSourceBinding;
import org.apache.kafka.common.Uuid;
import org.apache.kafka.common.utils.Utils;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class CanonicalTradeSourceGuardTest {

    private final CanonicalSourceBinding binding = new CanonicalSourceBinding("dwd-trades",
            Uuid.randomUuid().toString(), 12, KlineData.SCHEMA_ID);

    @Test
    void canonicalSymbolMustMatchBothKafkaKeyAndBoundPartition() {
        TradeEvent correct = trade();
        assertDoesNotThrow(() -> CanonicalTradeSourceGuard.requireRouting(correct, binding));
        var moved = correct.getSourcePosition();
        moved.setPartition((moved.getPartition() + 1) % 12);
        correct.setSourcePosition(moved);
        assertThrows(IllegalStateException.class, () -> CanonicalTradeSourceGuard.requireRouting(correct, binding));
        TradeEvent wrongKey = trade();
        var changedKey = wrongKey.getSourcePosition();
        changedKey.setKeyBase64(Base64.getEncoder().encodeToString("ETH-USDT".getBytes(StandardCharsets.UTF_8)));
        wrongKey.setSourcePosition(changedKey);
        assertThrows(IllegalStateException.class, () -> CanonicalTradeSourceGuard.requireRouting(wrongKey, binding));
    }

    @Test
    void missingCoordinatesAnotherTopicAndUnnormalizedSymbolsAreRejected() {
        TradeEvent missing = trade();
        missing.setSourcePosition(null);
        assertThrows(IllegalStateException.class, () -> CanonicalTradeSourceGuard.requireRouting(missing, binding));
        TradeEvent other = trade();
        var changedTopic = other.getSourcePosition();
        changedTopic.setTopic("another-topic");
        other.setSourcePosition(changedTopic);
        assertThrows(IllegalStateException.class, () -> CanonicalTradeSourceGuard.requireRouting(other, binding));
        TradeEvent raw = trade();
        raw.setSymbol("BTC_USDT");
        assertThrows(IllegalStateException.class, () -> CanonicalTradeSourceGuard.requireRouting(raw, binding));
    }

    private TradeEvent trade() {
        byte[] key = "BTC-USDT".getBytes(StandardCharsets.UTF_8);
        int partition = Utils.toPositive(Utils.murmur2(key)) % binding.partitions();
        return TradeEvent.builder().symbol("BTC-USDT").sourceSymbol("BTCUSDT").sourceExchange("binance")
                .eventTime(1_795_896_000_000L).tradeTime(1_795_896_000_000L)
                .price(BigDecimal.TEN).quantity(BigDecimal.ONE)
                .sourcePosition(new SourcePosition(binding.topic(), partition, 42,
                        Base64.getEncoder().encodeToString(key))).build();
    }
}
