package com.crypto.flink.function;

import org.apache.flink.util.ParameterTool;

import java.io.Serializable;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 跨交易所套利成本模型（可序列化，随 Flink 算子分发）。
 * <p>
 * 把原先硬编码在 {@link ArbitrageAnalysisFunction} 里的费率常量改为按交易所可配：
 * 真实世界中 taker 费因交易所/等级而异，往返成本必须按"买入腿所在交易所 + 卖出腿
 * 所在交易所"分别取费率。未配置的交易所回落到默认费率。
 * </p>
 *
 * <p>作业参数约定（{@code --key value} 形式，经 {@link #fromParameters} 解析）：</p>
 * <pre>
 *   --arbitrage.taker-fee.default 0.001        # 默认单腿 taker 费率
 *   --arbitrage.taker-fee.BINANCE 0.001        # 按交易所覆盖（交易所名大小写不敏感）
 *   --arbitrage.taker-fee.OKX 0.0008
 *   --arbitrage.slippage-buffer 0.0005         # 两腿合计滑点缓冲
 *   --arbitrage.min-net-spread 0.0             # 净价差最小触发门槛
 *   --arbitrage.high-severity-net-spread 0.005 # 升级 HIGH 严重度的净价差门槛
 * </pre>
 *
 * <p>当前模型隐含"双边余额对冲"假设（两所各备有余额、无需链上转账）；
 * "搬砖"模式的提币费与转账延迟成本不在此模型内，接入时应另立字段显式声明。</p>
 */
public final class ArbitrageCostModel implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 默认单腿 taker 费率：0.1%/腿（与历史硬编码值一致，保证默认行为不变） */
    public static final double DEFAULT_TAKER_FEE_PER_LEG = 0.001;
    /** 默认滑点缓冲（两腿合计）：0.05% */
    public static final double DEFAULT_SLIPPAGE_BUFFER = 0.0005;
    /** 默认净价差最小触发门槛 */
    public static final double DEFAULT_MIN_NET_SPREAD = 0.0;
    /** 默认 HIGH 严重度净价差门槛：0.5% */
    public static final double DEFAULT_HIGH_SEVERITY_NET_SPREAD = 0.005;

    private static final String PARAM_FEE_PREFIX = "arbitrage.taker-fee.";
    private static final String PARAM_FEE_DEFAULT = "arbitrage.taker-fee.default";
    private static final String PARAM_SLIPPAGE = "arbitrage.slippage-buffer";
    private static final String PARAM_MIN_NET_SPREAD = "arbitrage.min-net-spread";
    private static final String PARAM_HIGH_SEVERITY = "arbitrage.high-severity-net-spread";

    private final double defaultTakerFeePerLeg;
    /** key 统一为大写交易所名 */
    private final Map<String, Double> takerFeeByExchange;
    private final double slippageBuffer;
    private final double minNetSpread;
    private final double highSeverityNetSpread;

    public ArbitrageCostModel(double defaultTakerFeePerLeg,
                              Map<String, Double> takerFeeByExchange,
                              double slippageBuffer,
                              double minNetSpread,
                              double highSeverityNetSpread) {
        this.defaultTakerFeePerLeg = requireRate(defaultTakerFeePerLeg, "defaultTakerFeePerLeg");
        Map<String, Double> normalized = new HashMap<>();
        if (takerFeeByExchange != null) {
            takerFeeByExchange.forEach((ex, fee) ->
                    normalized.put(ex.toUpperCase(Locale.ROOT), requireRate(fee, "takerFee[" + ex + "]")));
        }
        this.takerFeeByExchange = normalized;
        this.slippageBuffer = requireRate(slippageBuffer, "slippageBuffer");
        this.minNetSpread = minNetSpread;
        this.highSeverityNetSpread = highSeverityNetSpread;
    }

    /** 全默认值模型（与历史硬编码行为完全一致） */
    public static ArbitrageCostModel defaults() {
        return new ArbitrageCostModel(DEFAULT_TAKER_FEE_PER_LEG, Map.of(),
                DEFAULT_SLIPPAGE_BUFFER, DEFAULT_MIN_NET_SPREAD, DEFAULT_HIGH_SEVERITY_NET_SPREAD);
    }

    /** 从 Flink 作业参数构建；未提供的参数回落默认值。 */
    public static ArbitrageCostModel fromParameters(ParameterTool params) {
        double defaultFee = params.getDouble(PARAM_FEE_DEFAULT, DEFAULT_TAKER_FEE_PER_LEG);
        Map<String, Double> byExchange = new HashMap<>();
        for (Map.Entry<String, String> entry : params.toMap().entrySet()) {
            String key = entry.getKey();
            if (key.startsWith(PARAM_FEE_PREFIX) && !key.equals(PARAM_FEE_DEFAULT)) {
                String exchange = key.substring(PARAM_FEE_PREFIX.length());
                byExchange.put(exchange, Double.parseDouble(entry.getValue()));
            }
        }
        return new ArbitrageCostModel(
                defaultFee,
                byExchange,
                params.getDouble(PARAM_SLIPPAGE, DEFAULT_SLIPPAGE_BUFFER),
                params.getDouble(PARAM_MIN_NET_SPREAD, DEFAULT_MIN_NET_SPREAD),
                params.getDouble(PARAM_HIGH_SEVERITY, DEFAULT_HIGH_SEVERITY_NET_SPREAD));
    }

    /** 指定交易所的单腿 taker 费率（未配置则回落默认） */
    public double takerFee(String exchange) {
        if (exchange == null) {
            return defaultTakerFeePerLeg;
        }
        return takerFeeByExchange.getOrDefault(exchange.toUpperCase(Locale.ROOT), defaultTakerFeePerLeg);
    }

    /** 往返总成本 = 买入腿费率 + 卖出腿费率 + 滑点缓冲 */
    public double roundTripCost(String buyExchange, String sellExchange) {
        return takerFee(buyExchange) + takerFee(sellExchange) + slippageBuffer;
    }

    public double slippageBuffer() {
        return slippageBuffer;
    }

    public double minNetSpread() {
        return minNetSpread;
    }

    public double highSeverityNetSpread() {
        return highSeverityNetSpread;
    }

    private static double requireRate(double value, String name) {
        if (value < 0 || value > 0.1) {
            throw new IllegalArgumentException(
                    name + " 必须在 [0, 0.1]（0~10%）范围内，实际: " + value);
        }
        return value;
    }

    @Override
    public String toString() {
        return "ArbitrageCostModel{defaultFee=" + defaultTakerFeePerLeg
                + ", byExchange=" + takerFeeByExchange
                + ", slippage=" + slippageBuffer
                + ", minNetSpread=" + minNetSpread
                + ", highSeverity=" + highSeverityNetSpread + '}';
    }
}
