package com.crypto.cognition.sandbox;

import com.crypto.common.exception.InvalidRequestParameterException;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.SymbolUtils;
import lombok.Builder;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 认知分析反事实 (What-If) 量化指标回放沙箱。
 * <p>
 * 用于对已发生的预警进行显式假设下的敏感性分析。系统读取用户指定转账的观测金额与目标时刻前后
 * 30 分钟行情，再按固定冲击系数和指数衰减生成一条 synthetic scenario，并重算 RSI。
 * 输出不是因果估计，也不得用于声称该转账实际导致了价格变化。
 * </p>
 *
 */
@Slf4j
@Service
public class CounterfactualReplayService {

    private static final double MAX_IMPACT_PCT = 0.20d;

    private final JdbcTemplate clickHouseJdbcTemplate;

    @Autowired
    public CounterfactualReplayService(
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    @Data
    @Builder
    public static class ReplayResult {
        private String symbol;
        private String targetTime;
        private String excludedTxHash;
        private double excludedVolumeUsd;
        private List<String> timestamps;
        private List<Double> realPrices;
        private List<Double> counterfactualPrices;
        private List<Double> realRsi;
        private List<Double> counterfactualRsi;
        private String narrative;
        private String provenance;
        private boolean causalClaim;
        private List<String> modelAssumptions;
    }

    @Data
    private static class RawPoint {
        private LocalDateTime time;
        private double price;
        private double volume;
    }

    /**
     * 执行反事实回放模拟。
     *
     * @param symbol             交易对
     * @param targetTimeStr      目标时间 (yyyy-MM-dd HH:mm:ss)
     * @param excludeWhaleTxHash 需排除的鲸鱼大额交易哈希
     * @return 量化回放结果 ReplayResult
     */
    public ReplayResult replay(String symbol, String targetTimeStr, String excludeWhaleTxHash) {
        log.info("启动反事实 What-If 回放模拟: symbol={}, targetTime={}, excludeHashPresent={}, excludeHashLength={}",
                symbol, targetTimeStr, excludeWhaleTxHash != null && !excludeWhaleTxHash.isBlank(),
                excludeWhaleTxHash == null ? 0 : excludeWhaleTxHash.length());

        LocalDateTime targetTime;
        try {
            targetTime = DateTimeUtil.parseUtcDateTimeFlexible(targetTimeStr);
        } catch (DateTimeException e) {
            throw new InvalidRequestParameterException("回放目标时间格式错误");
        }
        if (targetTime == null) {
            throw new InvalidRequestParameterException("回放目标时间不能为空");
        }

        try {
            DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
            String canonicalSymbol = SymbolUtils.normalizeSymbol(symbol);
            if (canonicalSymbol == null || !canonicalSymbol.matches("^[A-Z0-9]{1,20}-[A-Z0-9]{1,20}$")) {
                throw new InvalidRequestParameterException("symbol must use BASE-QUOTE format");
            }

            // 1. 确定查询区间：目标时间前后各 30 分钟
            LocalDateTime startTime = targetTime.minusMinutes(30);
            LocalDateTime endTime = targetTime.plusMinutes(30);

            // 2. 查询用户指定转账的观测金额。证据缺失时 fail-closed，禁止生成默认“鲸鱼大单”。
            if (excludeWhaleTxHash == null || excludeWhaleTxHash.isBlank()) {
                throw new InvalidRequestParameterException("excludeWhaleTxHash is required");
            }
            String queryTxSql = "SELECT amount_usd FROM dwd_onchain_transfer_norm FINAL " +
                    "WHERE tx_hash = ? AND std_symbol = ? AND block_time >= toDateTime(?, 'UTC') AND block_time <= toDateTime(?, 'UTC') " +
                    "ORDER BY block_time DESC, log_index DESC LIMIT 1";
            List<Double> valList;
            try {
                valList = clickHouseJdbcTemplate.query(
                        queryTxSql,
                        (rs, rowNum) -> rs.getDouble("amount_usd"),
                        excludeWhaleTxHash,
                        canonicalSymbol,
                        DateTimeUtil.format(startTime),
                        DateTimeUtil.format(endTime));
            } catch (DataAccessException e) {
                throw new IllegalStateException("excluded transfer evidence unavailable", e);
            }
            // 指定的转账在目标时间窗口内不存在是调用方输入问题，与查询失败区分开。
            if (valList.isEmpty() || valList.getFirst() == null
                    || !Double.isFinite(valList.getFirst()) || valList.getFirst() <= 0) {
                throw new InvalidRequestParameterException(
                        "excluded transfer not found within 30 minutes of targetTime for this symbol");
            }
            double excludedVolumeUsd = valList.getFirst();
            log.info("找到链上转账观测记录: hashLength={}, 金额=${}", excludeWhaleTxHash.length(), excludedVolumeUsd);

            // 3. 从 ClickHouse 查询前后 60 分钟的 1m K线
            String queryKlineSql = "SELECT open_time, close, volume FROM dws_kline_1m FINAL " +
                    "WHERE std_symbol = ? AND open_time >= toDateTime(?, 'UTC') AND open_time <= toDateTime(?, 'UTC') " +
                    "ORDER BY open_time ASC";

            List<RawPoint> rawPoints = clickHouseJdbcTemplate.query(queryKlineSql, (rs, rowNum) -> {
                RawPoint p = new RawPoint();
                // ClickHouse DateTime 存的是 UTC 墙钟；按 LocalDateTime 读取，避免 JVM 默认时区参与换算。
                p.setTime(rs.getObject("open_time", LocalDateTime.class));
                p.setPrice(rs.getDouble("close"));
                p.setVolume(rs.getDouble("volume"));
                return p;
            }, canonicalSymbol, DateTimeUtil.format(startTime), DateTimeUtil.format(endTime));

            rawPoints.removeIf(point -> point == null || point.getTime() == null
                    || !Double.isFinite(point.getPrice()) || point.getPrice() <= 0
                    || !Double.isFinite(point.getVolume()) || point.getVolume() < 0);
            if (rawPoints.isEmpty()) {
                throw new InvalidRequestParameterException("No dws_kline_1m data found for replay window: symbol="
                        + canonicalSymbol + ", start=" + startTime + ", end=" + endTime);
            }

            // 4. 执行反事实建模与价格冲击应用
            // 假设大单对价格的影响系数：每 1000 万美元的净交易产生 0.5% 的瞬间正向价格冲击，且在 30 分钟内呈指数衰减。
            double modelImpactPct = (excludedVolumeUsd / 10000000.0) * 0.005;
            if (!Double.isFinite(modelImpactPct) || modelImpactPct < 0) {
                throw new IllegalStateException("invalid modeled impact");
            }
            double maxImpactPct = Math.min(modelImpactPct, MAX_IMPACT_PCT);
            boolean impactCapped = modelImpactPct > MAX_IMPACT_PCT;
            log.info("反事实剔除冲击建模：预期瞬间冲击比例为 {}%", String.format("%.4f", maxImpactPct * 100));

            List<String> timestamps = new ArrayList<>();
            List<Double> realPrices = new ArrayList<>();
            List<Double> counterfactualPrices = new ArrayList<>();

            for (RawPoint point : rawPoints) {
                timestamps.add(point.getTime().format(formatter));
                realPrices.add(point.getPrice());

                double cfPrice = point.getPrice();
                // 仅对发生在 targetTime 之后的 K 线施加反事实平移（剔除该笔交易带来的涨幅冲击）
                if (point.getTime().isAfter(targetTime) || point.getTime().isEqual(targetTime)) {
                    long minutesAfter = java.time.Duration.between(targetTime, point.getTime()).toMinutes();
                    // 随着时间推移，价格冲击产生衰减 (例如每分钟衰减 3%，30分钟衰减到 40% 左右)
                    double decay = Math.exp(-0.03 * minutesAfter);
                    double impactPrice = point.getPrice() * maxImpactPct * decay;
                    cfPrice = point.getPrice() - impactPrice; // 剔除后，反事实价格应低于真实价格
                }
                counterfactualPrices.add(cfPrice);
            }

            // 5. 重新计算双轨 14 分钟 RSI
            List<Double> realRsi = computeRsi(realPrices, 14);
            List<Double> counterfactualRsi = computeRsi(counterfactualPrices, 14);

            // 6. 生成反事实智能结论叙事
            double lastReal = realPrices.get(realPrices.size() - 1);
            double lastCf = counterfactualPrices.get(counterfactualPrices.size() - 1);
            double finalDiffPct = (lastReal - lastCf) / lastCf * 100;

            List<String> assumptions = new ArrayList<>(List.of(
                    "positive price impact sensitivity: 0.5% per 10M USD",
                    "impact decay: exp(-0.03 * minutesAfter)",
                    "observed transfer amount is a scenario input, not causal proof"));
            if (impactCapped) {
                assumptions.add("modeled impact capped at 20% to keep the synthetic scenario bounded");
            }
            String narrative = String.format("### 反事实敏感性分析（非因果估计）\n\n" +
                            "- **观测输入**：链上哈希 `%.8s...` 的金额为 **$%s**。\n" +
                            "- **模型假设**：每 1000 万美元对应 0.5%% 正向价格冲击，并按 `exp(-0.03 × 分钟)` 衰减。\n" +
                            "- **情景偏离**：在上述假设下，目标时刻 synthetic scenario 相对观测价格偏移 **-%.3f%%**，区间尾部差异为 **%.3f%%**。\n" +
                            "- **指标结果**：观测 RSI 为 **%.1f**，情景 RSI 为 **%.1f**；该差异只描述模型敏感性，不证明转账导致行情变化。",
                    excludeWhaleTxHash, String.format("%,.0f", excludedVolumeUsd), maxImpactPct * 100, finalDiffPct,
                    realRsi.get(realRsi.size() - 1), counterfactualRsi.get(counterfactualRsi.size() - 1));

            return ReplayResult.builder()
                    .symbol(canonicalSymbol)
                    .targetTime(DateTimeUtil.formatUtcInstant(targetTime))
                    .excludedTxHash(excludeWhaleTxHash)
                    .excludedVolumeUsd(excludedVolumeUsd)
                    .timestamps(timestamps)
                    .realPrices(realPrices)
                    .counterfactualPrices(counterfactualPrices)
                    .realRsi(realRsi)
                    .counterfactualRsi(counterfactualRsi)
                    .narrative(narrative)
                    .provenance("OBSERVED_INPUT_WITH_SYNTHETIC_SCENARIO")
                    .causalClaim(false)
                    .modelAssumptions(assumptions)
                    .build();

        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            log.error("反事实回放模拟发生异常", e);
            throw new RuntimeException("Counterfactual replay simulation failed: " + e.getMessage(), e);
        }
    }

    /**
     * 极速计算双精度数组的 14 分钟经典 RSI 指标
     */
    private List<Double> computeRsi(List<Double> prices, int period) {
        List<Double> rsiList = new ArrayList<>();
        if (prices.size() < 2) {
            for (int i = 0; i < prices.size(); i++) rsiList.add(50.0);
            return rsiList;
        }

        // 初始化前段为 50.0
        for (int i = 0; i < Math.min(period, prices.size()); i++) {
            rsiList.add(50.0);
        }

        double avgGain = 0.0;
        double avgLoss = 0.0;

        // 计算第一个窗口的 avgGain 和 avgLoss
        for (int i = 1; i <= period && i < prices.size(); i++) {
            double diff = prices.get(i) - prices.get(i - 1);
            if (diff > 0) {
                avgGain += diff;
            } else {
                avgLoss -= diff;
            }
        }
        int availableDifferences = Math.min(period, prices.size() - 1);
        if (availableDifferences <= 0) {
            return rsiList;
        }
        avgGain /= availableDifferences;
        avgLoss /= availableDifferences;

        if (period < prices.size()) {
            rsiList.add(rsiValue(avgGain, avgLoss));
        }

        // 滑动窗口平滑计算 RSI
        for (int i = period + 1; i < prices.size(); i++) {
            double diff = prices.get(i) - prices.get(i - 1);
            double gain = diff > 0 ? diff : 0.0;
            double loss = diff < 0 ? -diff : 0.0;

            avgGain = (avgGain * (period - 1) + gain) / period;
            avgLoss = (avgLoss * (period - 1) + loss) / period;

            rsiList.add(rsiValue(avgGain, avgLoss));
        }

        return rsiList;
    }

    private double rsiValue(double avgGain, double avgLoss) {
        if (avgLoss == 0.0) {
            return avgGain == 0.0 ? 50.0 : 100.0;
        }
        double rs = avgGain / avgLoss;
        return 100.0 - (100.0 / (1.0 + rs));
    }
}
