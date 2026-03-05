package com.crypto.flink.function;

import com.crypto.common.entity.TradeEvent;
import com.crypto.flink.analytics.EnhancedAlertEngine.Alert;
import com.crypto.flink.analytics.EnhancedAlertEngine.AlertSeverity;
import com.crypto.flink.analytics.EnhancedAlertEngine.AlertType;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.functions.OpenContext;
import org.apache.flink.api.common.state.MapState;
import org.apache.flink.api.common.state.MapStateDescriptor;
import org.apache.flink.api.common.typeinfo.TypeInformation;
import org.apache.flink.api.common.typeinfo.Types;
import org.apache.flink.streaming.api.functions.KeyedProcessFunction;
import org.apache.flink.util.Collector;
import org.apache.flink.util.OutputTag;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;

/**
 * 实时跨交易所套利分析函数
 */
@Slf4j
public class ArbitrageAnalysisFunction extends KeyedProcessFunction<String, TradeEvent, TradeEvent> {

    private static final long serialVersionUID = 1L;
    private static final double ARBITRAGE_THRESHOLD_PERCENT = 0.001; // 0.1%
    private static final long MAX_STALE_TIME_MS = 10000;

    public static final OutputTag<Alert> ARBITRAGE_ALERTS = new OutputTag<>("arbitrage-alerts", TypeInformation.of(Alert.class));

    private transient MapState<String, Double> exchangePrices;
    private transient MapState<String, Long> exchangeTimes;

    @Override
    public void open(OpenContext openContext) {
        exchangePrices = getRuntimeContext().getMapState(new MapStateDescriptor<>("ex-prices", Types.STRING, Types.DOUBLE));
        exchangeTimes = getRuntimeContext().getMapState(new MapStateDescriptor<>("ex-times", Types.STRING, Types.LONG));
    }

    @Override
    public void processElement(TradeEvent trade, Context ctx, Collector<TradeEvent> out) throws Exception {
        String symbol = trade.getSymbol();
        String exchange = trade.getSourceExchange();
        if (exchange == null) exchange = "UNKNOWN";
        
        double price = trade.getPrice().doubleValue();
        long ts = (ctx.timestamp() != null) ? ctx.timestamp() : System.currentTimeMillis();

        exchangePrices.put(exchange, price);
        exchangeTimes.put(exchange, ts);

        double minPrice = Double.MAX_VALUE;
        double maxPrice = Double.MIN_VALUE;
        String minEx = "";
        String maxEx = "";
        int activeCount = 0;

        for (Map.Entry<String, Double> entry : exchangePrices.entries()) {
            String ex = entry.getKey();
            double p = entry.getValue();
            long t = (exchangeTimes.get(ex) != null) ? exchangeTimes.get(ex) : 0L;

            if (ts - t < MAX_STALE_TIME_MS) {
                if (p < minPrice) {
                    minPrice = p;
                    minEx = ex;
                }
                if (p > maxPrice) {
                    maxPrice = p;
                    maxEx = ex;
                }
                activeCount++;
            }
        }

        if (activeCount >= 2 && minPrice > 0 && minPrice != Double.MAX_VALUE) {
            double spread = (maxPrice - minPrice) / minPrice;
            if (spread >= ARBITRAGE_THRESHOLD_PERCENT) {
                Alert alert = new Alert();
                alert.setSymbol(symbol);
                alert.setType(AlertType.ARBITRAGE_OPPORTUNITY);
                alert.setSeverity(spread > 0.005 ? AlertSeverity.HIGH : AlertSeverity.MEDIUM);
                alert.setConfidence(0.9);
                alert.setMessage(String.format("套利机会！%s 价差 %.2f%% [低:%s(%.2f), 高:%s(%.2f)]",
                        symbol, spread * 100, minEx, minPrice, maxEx, maxPrice));
                alert.setTimestamp(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
                alert.setScore((int)(spread * 10000));
                ctx.output(ARBITRAGE_ALERTS, alert);
            }
        }
        out.collect(trade);
    }
}
