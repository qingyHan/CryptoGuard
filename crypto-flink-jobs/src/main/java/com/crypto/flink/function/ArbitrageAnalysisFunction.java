package com.crypto.flink.function;

import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.functions.OpenContext;
import org.apache.flink.api.common.state.MapState;
import org.apache.flink.api.common.state.MapStateDescriptor;
import org.apache.flink.api.common.state.ValueState;
import org.apache.flink.api.common.state.ValueStateDescriptor;
import org.apache.flink.api.common.typeinfo.TypeInformation;
import org.apache.flink.api.common.typeinfo.Types;
import org.apache.flink.streaming.api.functions.KeyedProcessFunction;
import org.apache.flink.util.Collector;
import org.apache.flink.util.OutputTag;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

import com.crypto.common.entity.TradeEvent;

/**
 * 实时跨交易所套利分析函数
 * <p>
 * 检测同一交易对在多个交易所之间超过阈值的价差，生成
 * {@link com.crypto.common.enums.AlertType#ARBITRAGE_OPPORTUNITY} 预警。
 * 输出类型统一为 {@link AlertRecord}，与其他预警 Job 保持相同 Kafka 消息格式。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0 (重构于 2.1.0：OutputTag 类型从 EnhancedAlertEngine.Alert 改为 AlertRecord)
 */
@Slf4j
public class ArbitrageAnalysisFunction extends KeyedProcessFunction<String, TradeEvent, TradeEvent> {

    private static final long serialVersionUID = 1L;

    /** 套利价差触发阈值：0.1% */
    private static final double ARBITRAGE_THRESHOLD_PERCENT = 0.001;
    /** 价格数据过期时间（毫秒）：超过此时间的交易所报价视为陈旧 */
    private static final long MAX_STALE_TIME_MS = 10_000L;

    /**
     * 套利预警 SideOutput，类型统一为 {@link AlertRecord}，
     * 确保 {@code KlineAggregationJob} 可与其他预警流 union 后写入 {@code crypto-alerts}。
     */
    public static final OutputTag<AlertRecord> ARBITRAGE_ALERTS =
            new OutputTag<>("arbitrage-alerts", TypeInformation.of(AlertRecord.class));

    private transient MapState<String, Double> exchangePrices;
    private transient MapState<String, Long>   exchangeTimes;
    private transient ValueState<Boolean> arbitrageActiveState;

    @Override
    public void open(OpenContext openContext) {
        exchangePrices = getRuntimeContext().getMapState(
                new MapStateDescriptor<>("ex-prices", Types.STRING, Types.DOUBLE));
        exchangeTimes  = getRuntimeContext().getMapState(
                new MapStateDescriptor<>("ex-times",  Types.STRING, Types.LONG));
        arbitrageActiveState = getRuntimeContext().getState(
                new ValueStateDescriptor<>("arbitrage-active", Types.BOOLEAN));
    }

    @Override
    public void processElement(TradeEvent trade, Context ctx, Collector<TradeEvent> out) throws Exception {
        String symbol   = trade.getSymbol();
        String exchange = trade.getSourceExchange() != null ? trade.getSourceExchange() : "UNKNOWN";
        double price    = trade.getPrice().doubleValue();
        long   ts       = (ctx.timestamp() != null) ? ctx.timestamp() : System.currentTimeMillis();

        exchangePrices.put(exchange, price);
        exchangeTimes.put(exchange, ts);

        double minPrice  = Double.MAX_VALUE;
        double maxPrice  = -Double.MAX_VALUE;
        String minEx     = "";
        String maxEx     = "";
        int    activeCount = 0;

        for (Map.Entry<String, Double> entry : exchangePrices.entries()) {
            String ex = entry.getKey();
            double p  = entry.getValue();
            Long   t  = exchangeTimes.get(ex);
            if (t != null && (ts - t) < MAX_STALE_TIME_MS) {
                if (p < minPrice) { minPrice = p; minEx = ex; }
                if (p > maxPrice) { maxPrice = p; maxEx = ex; }
                activeCount++;
            }
        }

        if (activeCount >= 2 && minPrice > 0 && minPrice != Double.MAX_VALUE) {
            double spread = (maxPrice - minPrice) / minPrice;
            if (spread >= ARBITRAGE_THRESHOLD_PERCENT) {
                if (!Boolean.TRUE.equals(arbitrageActiveState.value())) {
                    arbitrageActiveState.update(true);
                    AlertRecord alert = buildArbitrageAlert(
                            symbol, spread, minEx, minPrice, maxEx, maxPrice, trade.getPrice(), activeCount);
                    ctx.output(ARBITRAGE_ALERTS, alert);
                    log.info("套利机会: symbol={}, spreadPct={}, low={}({}), high={}({})",
                            symbol,
                            String.format("%.4f%%", spread * 100),
                            minEx, minPrice,
                            maxEx, maxPrice);
                }
            } else {
                arbitrageActiveState.clear();
            }
        } else {
            arbitrageActiveState.clear();
        }

        out.collect(trade);
    }

    // ── 私有方法 ──────────────────────────────────────────────────────────────

    private AlertRecord buildArbitrageAlert(String symbol, double spread,
                                             String minEx, double minPrice,
                                             String maxEx, double maxPrice,
                                             BigDecimal currentPrice,
                                             int exchangeCount) {
        AlertSeverity severity = spread > 0.005 ? AlertSeverity.HIGH : AlertSeverity.MEDIUM;
        String message = String.format(
                "套利机会！%s 价差 %.2f%% [低:%s(%.2f), 高:%s(%.2f)]",
                symbol, spread * 100, minEx, minPrice, maxEx, maxPrice);

        Map<String, Object> metadata = new HashMap<>();
        metadata.put("spread",      spread);
        metadata.put("spreadPct",   spread * 100);
        metadata.put("minExchange", minEx);
        metadata.put("minPrice",    minPrice);
        metadata.put("maxExchange", maxEx);
        metadata.put("maxPrice",    maxPrice);
        metadata.put("exchangeCount", exchangeCount);
        metadata.put("confidence",  0.9);
        metadata.put("score",       (int) (spread * 10000));

        LocalDateTime now = DateTimeUtil.nowUtc();
        return AlertRecord.builder()
                .alertId(AlertRecord.generateAlertId())
                .alertType(AlertType.ARBITRAGE_OPPORTUNITY)
                .symbol(symbol)
                .severity(severity)
                .triggerTime(now)
                .currentPrice(currentPrice)
                .changePercent(BigDecimal.valueOf(spread * 100))
                .message(message)
                .metadata(metadata)
                .isRead(false)
                .createdAt(now)
                .build();
    }
}
