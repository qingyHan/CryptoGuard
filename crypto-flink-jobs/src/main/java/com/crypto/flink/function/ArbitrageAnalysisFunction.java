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
 * </p> (重构于 2.1.0：OutputTag 类型从 EnhancedAlertEngine.Alert 改为 AlertRecord)
 */
@Slf4j
public class ArbitrageAnalysisFunction extends KeyedProcessFunction<String, TradeEvent, TradeEvent> {

    private static final long serialVersionUID = 1L;

    /*
     * 跨交易所套利成本模型 —— 价差必须覆盖真实交易成本后仍有净利，才算"机会"。
     * 旧实现用裸价差 0.1% 触发，但 0.1% 价差扣掉双边 taker 费(≈0.2%)就已是净亏损，
     * 会把注定亏损的单子标成 confidence 0.9 的"机会"。这里改为：
     *     净价差 = 毛价差 − 往返成本，  netSpread > minNetSpread 才触发。
     * 费率/滑点/门槛由 ArbitrageCostModel 提供（按交易所可配，作业参数注入），
     * 往返成本按"买入腿交易所 + 卖出腿交易所"分别取费率。
     */
    private final ArbitrageCostModel costModel;

    /** 价格数据过期时间（毫秒）：超过此时间的交易所报价视为陈旧 */
    private static final long MAX_STALE_TIME_MS = 10_000L;

    /** 默认成本模型（与历史硬编码常量等价：0.1%/腿 + 0.05% 滑点） */
    public ArbitrageAnalysisFunction() {
        this(ArbitrageCostModel.defaults());
    }

    public ArbitrageAnalysisFunction(ArbitrageCostModel costModel) {
        this.costModel = costModel;
    }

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
            double grossSpread   = (maxPrice - minPrice) / minPrice;
            // 买入腿在低价所(minEx)、卖出腿在高价所(maxEx)，费率按腿分别取
            double roundTripCost = costModel.roundTripCost(minEx, maxEx);
            double netSpread     = grossSpread - roundTripCost;
            // 关键修正：只有"扣掉往返成本后仍有净利"才是真正可套利的机会
            if (netSpread > costModel.minNetSpread()) {
                if (!Boolean.TRUE.equals(arbitrageActiveState.value())) {
                    arbitrageActiveState.update(true);
                    AlertRecord alert = buildArbitrageAlert(
                            symbol, grossSpread, netSpread, roundTripCost,
                            minEx, minPrice, maxEx, maxPrice,
                            trade.getPrice(), activeCount);
                    ctx.output(ARBITRAGE_ALERTS, alert);
                    log.info("套利机会: symbol={}, 毛价差={}, 净价差={}, low={}({}), high={}({})",
                            symbol,
                            String.format("%.4f%%", grossSpread * 100),
                            String.format("%.4f%%", netSpread * 100),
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

    private AlertRecord buildArbitrageAlert(String symbol, double grossSpread, double netSpread,
                                             double roundTripCost,
                                             String minEx, double minPrice,
                                             String maxEx, double maxPrice,
                                             BigDecimal currentPrice,
                                             int exchangeCount) {
        // 严重度按"净价差"分级（扣成本后的真实利润），而非毛价差
        AlertSeverity severity = netSpread > costModel.highSeverityNetSpread()
                ? AlertSeverity.HIGH : AlertSeverity.MEDIUM;
        // confidence 由净利空间推导：净利越厚、可信度越高（上限 0.95），不再恒为 0.9
        double confidence = Math.min(0.95, 0.6 + netSpread * 40);
        String message = String.format(
                "套利机会！%s 净价差 %.2f%%（毛 %.2f%%，已扣成本 %.2f%%）[低:%s(%.2f), 高:%s(%.2f)]",
                symbol, netSpread * 100, grossSpread * 100, roundTripCost * 100,
                minEx, minPrice, maxEx, maxPrice);

        Map<String, Object> metadata = new HashMap<>();
        metadata.put("grossSpread",     grossSpread);
        metadata.put("grossSpreadPct",  grossSpread * 100);
        metadata.put("netSpread",       netSpread);
        metadata.put("netSpreadPct",    netSpread * 100);
        metadata.put("roundTripCost",   roundTripCost);
        metadata.put("buyLegFee",       costModel.takerFee(minEx));
        metadata.put("sellLegFee",      costModel.takerFee(maxEx));
        metadata.put("slippageBuffer",  costModel.slippageBuffer());
        metadata.put("minExchange", minEx);
        metadata.put("minPrice",    minPrice);
        metadata.put("maxExchange", maxEx);
        metadata.put("maxPrice",    maxPrice);
        metadata.put("exchangeCount", exchangeCount);
        metadata.put("confidence",  confidence);
        metadata.put("score",       (int) (netSpread * 10000));

        LocalDateTime now = DateTimeUtil.nowUtc();
        return AlertRecord.builder()
                .alertId(AlertRecord.generateAlertId())
                .alertType(AlertType.ARBITRAGE_OPPORTUNITY)
                .symbol(symbol)
                .sourceExchange("composite")
                .severity(severity)
                .triggerTime(now)
                .currentPrice(currentPrice)
                .changePercent(BigDecimal.valueOf(netSpread * 100))
                .message(message)
                .metadata(metadata)
                .isRead(false)
                .createdAt(now)
                .build();
    }
}
