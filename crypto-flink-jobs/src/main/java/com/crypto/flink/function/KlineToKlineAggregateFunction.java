package com.crypto.flink.function;

import com.crypto.common.entity.KlineData;
import com.crypto.common.lineage.CanonicalKlineContract;
import org.apache.flink.api.common.functions.AggregateFunction;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 1m KlineData → 较长周期 KlineData 的聚合器，用于 5m/15m/1h 级联聚合。
 * <p>
 * 原方案：5m/15m/1h 各自从 raw TradeEvent 重新 keyBy + window + aggregate，
 * 相当于把同一份 trade 流复制 3 份 shuffle，浪费网络与算力。
 * 改造后：上游产出 1m KlineData，下游窗口直接从 1m 流再次降采样，shuffle 量 ≈ 1m K 线条数。
 * </p>
 * <p>
 * 聚合语义：
 * <ul>
 * <li>open = 窗口内最早一根 1m K 线的 open</li>
 * <li>close = 窗口内最晚一根 1m K 线的 close</li>
 * <li>high = max(high)；low = min(low)</li>
 * <li>volume / quoteVolume / trades = 求和</li>
 * <li>openTime / closeTime 由 ProcessWindowFunction 在 select 时基于窗口边界设置</li>
 * </ul>
 * </p>
 */
public class KlineToKlineAggregateFunction
        implements AggregateFunction<KlineData, KlineToKlineAggregateFunction.Acc, KlineData> {

    private static final long serialVersionUID = 1L;

    public static class Acc implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
        public String symbol;
        public BigDecimal open;
        public BigDecimal high;
        public BigDecimal low;
        public BigDecimal close;
        public BigDecimal volume = BigDecimal.ZERO;
        public BigDecimal quoteVolume = BigDecimal.ZERO;
        public long trades = 0L;
        public long sourceVersion;
        public Map<Long, Long> sourceRevisions = new java.util.TreeMap<>();
        public LocalDateTime firstOpenTime;
        public LocalDateTime lastCloseTime;
        /** 窗口内每个 1m 桶只保留最新快照，迟到更新不得再次累加成交量。 */
        public Map<LocalDateTime, KlineData> points = new LinkedHashMap<>();
    }

    @Override
    public Acc createAccumulator() {
        return new Acc();
    }

    @Override
    public Acc add(KlineData k, Acc acc) {
        CanonicalKlineContract.require(k);
        LocalDateTime pointKey = k.getOpenTime();
        KlineData previous = acc.points.get(pointKey);
        if (!isNewerSnapshot(previous, k)) {
            return acc;
        }
        acc.points.put(pointKey, k);
        recompute(acc);
        return acc;
    }

    private static void recompute(Acc acc) {
        acc.symbol = null;
        acc.open = acc.high = acc.low = acc.close = null;
        acc.volume = BigDecimal.ZERO;
        acc.quoteVolume = BigDecimal.ZERO;
        acc.trades = 0L;
        acc.sourceVersion = 0L;
        acc.sourceRevisions = new java.util.TreeMap<>();
        acc.firstOpenTime = null;
        acc.lastCloseTime = null;
        for (KlineData k : acc.points.values()) {
            if (acc.symbol == null) {
                acc.symbol = k.getSymbol();
            }
            // 以 openTime 判定先后；新一根 1m K 线总是覆盖 close
            if (acc.firstOpenTime == null
                    || (k.getOpenTime() != null && k.getOpenTime().isBefore(acc.firstOpenTime))) {
                acc.firstOpenTime = k.getOpenTime();
                acc.open = k.getOpen();
            }
            if (acc.lastCloseTime == null
                    || (k.getCloseTime() != null && k.getCloseTime().isAfter(acc.lastCloseTime))) {
                acc.lastCloseTime = k.getCloseTime();
                acc.close = k.getClose();
            }
            if (k.getHigh() != null) {
                acc.high = (acc.high == null) ? k.getHigh() : acc.high.max(k.getHigh());
            }
            if (k.getLow() != null) {
                acc.low = (acc.low == null) ? k.getLow() : acc.low.min(k.getLow());
            }
            if (k.getVolume() != null) {
                acc.volume = acc.volume.add(k.getVolume());
            }
            if (k.getQuoteVolume() != null) {
                acc.quoteVolume = acc.quoteVolume.add(k.getQuoteVolume());
            }
            acc.trades += Math.max(0, k.getTrades() == null ? 0 : k.getTrades());
            // 逐项修订均为正数；总和用于合同一致性校验，读侧仍须逐项比较输入。
            acc.sourceVersion = Math.addExact(acc.sourceVersion, k.getSourceVersion());
            acc.sourceRevisions.putAll(CanonicalKlineContract.sourceInputs(k));
        }
    }

    private static boolean isNewerSnapshot(KlineData existing, KlineData candidate) {
        return CanonicalKlineContract.replaces(existing, candidate);
    }

    @Override
    public KlineData getResult(Acc acc) {
        if (acc.symbol == null) return null;
        return KlineData.builder()
                .symbol(acc.symbol)
                .open(acc.open)
                .high(acc.high)
                .low(acc.low)
                .close(acc.close)
                .volume(acc.volume)
                .quoteVolume(acc.quoteVolume)
                .trades((int) Math.min(Integer.MAX_VALUE, acc.trades))
                .openTime(acc.firstOpenTime)
                .closeTime(acc.lastCloseTime)
                .sourceVersion(acc.sourceVersion)
                .sourceRevisions(new java.util.TreeMap<>(acc.sourceRevisions))
                .build();
    }

    @Override
    public Acc merge(Acc a, Acc b) {
        if (a == null) return b;
        if (b == null) return a;
        if (a.points == null) a.points = new LinkedHashMap<>();
        if (b.points != null) {
            for (Map.Entry<LocalDateTime, KlineData> entry : b.points.entrySet()) {
                KlineData existing = a.points.get(entry.getKey());
                KlineData candidate = entry.getValue();
                if (isNewerSnapshot(existing, candidate)) {
                    a.points.put(entry.getKey(), candidate);
                }
            }
        }
        recompute(a);
        return a;
    }
}
