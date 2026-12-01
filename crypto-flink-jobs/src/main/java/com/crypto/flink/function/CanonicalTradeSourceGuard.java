package com.crypto.flink.function;

import com.crypto.common.entity.TradeEvent;
import com.crypto.common.lineage.SourcePosition;
import com.crypto.common.lineage.SourceRevision;
import com.crypto.common.utils.SymbolUtils;
import com.crypto.flink.config.CanonicalSourceBinding;
import com.crypto.flink.config.ClickHouseJdbcUtils;
import org.apache.flink.api.common.functions.OpenContext;
import org.apache.flink.streaming.api.functions.ProcessFunction;
import org.apache.flink.util.Collector;
import org.apache.kafka.common.utils.Utils;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.Arrays;
import java.util.Base64;

/** 无状态来源校验：启动时核对命名空间，每条输入核对路由与位置。 */
public final class CanonicalTradeSourceGuard extends ProcessFunction<TradeEvent, TradeEvent> {

    private static final long serialVersionUID = 1L;

    private final CanonicalSourceBinding binding;
    private final String servers;
    private final String clickhouseUrl;
    private final String password;
    private final int timeoutSeconds;

    public CanonicalTradeSourceGuard(CanonicalSourceBinding binding, String servers,
            String clickhouseUrl, String password, int timeoutSeconds) {
        this.binding = java.util.Objects.requireNonNull(binding);
        this.servers = servers;
        this.clickhouseUrl = clickhouseUrl;
        this.password = password;
        if (timeoutSeconds <= 0) throw new IllegalArgumentException("Source binding timeout must be positive");
        this.timeoutSeconds = timeoutSeconds;
    }

    @Override
    public void open(OpenContext context) throws Exception {
        binding.requireSameSource(CanonicalSourceBinding.inspect(servers, binding.topic(), timeoutSeconds));
        try (Connection connection = ClickHouseJdbcUtils.openConnection(clickhouseUrl,
                ClickHouseJdbcUtils.connectionProperties(password))) {
            binding.requireRegistered(connection, timeoutSeconds);
        }
    }

    @Override
    public void processElement(TradeEvent trade, Context context, Collector<TradeEvent> output) {
        requireRouting(trade, binding);
        output.collect(trade);
    }

    static void requireRouting(TradeEvent trade, CanonicalSourceBinding binding) {
        SourcePosition position = trade == null ? null : trade.getSourcePosition();
        if (position == null || !trade.isValid() || !binding.topic().equals(position.getTopic())
                || position.getPartition() < 0 || position.getPartition() >= binding.partitions()
                || !trade.getSymbol().equals(SymbolUtils.normalizeSymbol(trade.getSymbol()))
                || position.getKeyBase64() == null) {
            throw new IllegalStateException("Trade does not satisfy the canonical source binding");
        }
        SourceRevision.fromKafkaOffset(position.getOffset());
        byte[] symbol = trade.getSymbol().getBytes(StandardCharsets.UTF_8);
        byte[] key = Base64.getDecoder().decode(position.getKeyBase64());
        if (!Arrays.equals(symbol, key)
                || Utils.toPositive(Utils.murmur2(key)) % binding.partitions() != position.getPartition()) {
            throw new IllegalStateException("Trade key or partition violates canonical symbol routing");
        }
    }
}
