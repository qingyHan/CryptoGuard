package com.crypto.common.analytics;

import com.crypto.common.entity.DepthEvent;
import com.crypto.common.entity.OrderBookLevel;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * 盘口微观结构分析（纯函数，基于真实 {@link DepthEvent} top-N 快照）。
 * <p>
 * 提供"吃单模拟（walk the book）"、价差、指定深度内的流动性、簿不平衡、可成交量等
 * 指标，把套利/风控判断从"价差存在"升级为"在 X 数量内实际能以什么均价成交、净利是否为正"。
 * </p>
 *
 * <p>所有计算用 BigDecimal，避免 double 累加误差。买单吃 asks（从卖一向上），
 * 卖单吃 bids（从买一向下）。</p>
 *
 */
public final class OrderBookAnalytics {

    private static final int SCALE = 12;

    private OrderBookAnalytics() {
    }

    /** 吃单方向。 */
    public enum Side { BUY, SELL }

    /**
     * 吃单模拟结果。
     *
     * @param requestedBaseQty 请求成交的基础币数量
     * @param filledBaseQty    实际成交数量（簿深度不足时 < requested）
     * @param avgFillPrice     成交量加权均价（VWAP）；完全无法成交时为 null
     * @param quoteSpent       吃单消耗/获得的计价币金额（BUY=花费，SELL=获得）
     * @param slippageVsMid    相对中间价的滑点比例（BUY 为正=买贵了，SELL 为正=卖便宜了）；中间价不可得时 null
     * @param levelsConsumed   吃穿的档位数
     * @param fullyFilled      是否完全成交
     */
    public record Fill(
            BigDecimal requestedBaseQty,
            BigDecimal filledBaseQty,
            BigDecimal avgFillPrice,
            BigDecimal quoteSpent,
            BigDecimal slippageVsMid,
            int levelsConsumed,
            boolean fullyFilled) {
    }

    /**
     * 模拟以市价吃单 {@code baseQty} 基础币。
     *
     * @param depth   盘口快照
     * @param side    BUY 吃 asks / SELL 吃 bids
     * @param baseQty 目标成交的基础币数量（&gt; 0）
     */
    public static Fill walkTheBook(DepthEvent depth, Side side, BigDecimal baseQty) {
        if (depth == null || side == null || baseQty == null || baseQty.signum() <= 0) {
            return new Fill(baseQty, BigDecimal.ZERO, null, BigDecimal.ZERO, null, 0, false);
        }
        List<OrderBookLevel> book = side == Side.BUY ? depth.getAsks() : depth.getBids();
        BigDecimal mid = depth.midPrice();

        BigDecimal remaining = baseQty;
        BigDecimal filled = BigDecimal.ZERO;
        BigDecimal quote = BigDecimal.ZERO;
        int levels = 0;

        if (book != null) {
            for (OrderBookLevel lv : book) {
                if (remaining.signum() <= 0) {
                    break;
                }
                if (lv == null || lv.getPrice() == null || lv.getQuantity() == null
                        || lv.getPrice().signum() <= 0 || lv.getQuantity().signum() <= 0) {
                    continue;
                }
                BigDecimal take = lv.getQuantity().min(remaining);
                quote = quote.add(take.multiply(lv.getPrice()));
                filled = filled.add(take);
                remaining = remaining.subtract(take);
                levels++;
            }
        }

        BigDecimal avg = filled.signum() > 0
                ? quote.divide(filled, SCALE, RoundingMode.HALF_UP)
                : null;
        BigDecimal slippage = (avg != null && mid != null && mid.signum() > 0)
                ? slippage(side, avg, mid)
                : null;
        boolean full = remaining.signum() <= 0;
        return new Fill(baseQty, filled, avg, quote, slippage, levels, full);
    }

    /**
     * 给定计价币预算（如 10000 USDT），求该方向能成交的基础币数量与均价。
     * 适合"我有 N 美金，市价能买到多少、均价多少"。由于调用方没有提供基础币目标量，
     * 返回结果中的 {@code requestedBaseQty} 为 {@code null}，预算本身由 {@code quoteSpent}
     * 与 {@code fullyFilled} 表达。
     */
    public static Fill walkTheBookByQuote(DepthEvent depth, Side side, BigDecimal quoteBudget) {
        if (depth == null || side == null || quoteBudget == null || quoteBudget.signum() <= 0) {
            return new Fill(BigDecimal.ZERO, BigDecimal.ZERO, null, BigDecimal.ZERO, null, 0, false);
        }
        List<OrderBookLevel> book = side == Side.BUY ? depth.getAsks() : depth.getBids();
        BigDecimal mid = depth.midPrice();

        BigDecimal budgetLeft = quoteBudget;
        BigDecimal filled = BigDecimal.ZERO;
        BigDecimal quote = BigDecimal.ZERO;
        int levels = 0;

        if (book != null) {
            for (OrderBookLevel lv : book) {
                if (budgetLeft.signum() <= 0) {
                    break;
                }
                if (lv == null || lv.getPrice() == null || lv.getQuantity() == null
                        || lv.getPrice().signum() <= 0 || lv.getQuantity().signum() <= 0) {
                    continue;
                }
                BigDecimal levelNotional = lv.getPrice().multiply(lv.getQuantity());
                BigDecimal spendHere = levelNotional.min(budgetLeft);
                BigDecimal qtyHere = spendHere.divide(lv.getPrice(), SCALE, RoundingMode.HALF_UP);
                quote = quote.add(spendHere);
                filled = filled.add(qtyHere);
                budgetLeft = budgetLeft.subtract(spendHere);
                levels++;
            }
        }

        BigDecimal avg = filled.signum() > 0
                ? quote.divide(filled, SCALE, RoundingMode.HALF_UP)
                : null;
        BigDecimal slippage = (avg != null && mid != null && mid.signum() > 0)
                ? slippage(side, avg, mid)
                : null;
        boolean full = budgetLeft.signum() <= 0;
        return new Fill(null, filled, avg, quote, slippage, levels, full);
    }

    /** 绝对价差 = 卖一 − 买一；任一缺失返回 null。 */
    public static BigDecimal spread(DepthEvent depth) {
        if (depth == null) {
            return null;
        }
        BigDecimal bid = depth.bestBid();
        BigDecimal ask = depth.bestAsk();
        if (bid == null || ask == null) {
            return null;
        }
        return ask.subtract(bid);
    }

    /** 相对价差 = (卖一 − 买一) / 中间价；任一缺失返回 null。 */
    public static BigDecimal relativeSpread(DepthEvent depth) {
        BigDecimal spread = spread(depth);
        BigDecimal mid = depth == null ? null : depth.midPrice();
        if (spread == null || mid == null || mid.signum() <= 0) {
            return null;
        }
        return spread.divide(mid, SCALE, RoundingMode.HALF_UP);
    }

    /**
     * 簿不平衡 = (买盘量 − 卖盘量) / (买盘量 + 卖盘量)，范围 [-1, 1]，
     * 仅统计中间价 ±{@code pct} 比例内的档位。正值=买压强。
     */
    public static BigDecimal imbalance(DepthEvent depth, BigDecimal pct) {
        if (depth == null || pct == null || pct.signum() <= 0) {
            return null;
        }
        BigDecimal mid = depth.midPrice();
        if (mid == null || mid.signum() <= 0) {
            return null;
        }
        BigDecimal lowBound = mid.multiply(BigDecimal.ONE.subtract(pct));
        BigDecimal highBound = mid.multiply(BigDecimal.ONE.add(pct));
        BigDecimal bidVol = sumQtyWithinPrice(depth.getBids(), lowBound, null);
        BigDecimal askVol = sumQtyWithinPrice(depth.getAsks(), null, highBound);
        BigDecimal total = bidVol.add(askVol);
        if (total.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        return bidVol.subtract(askVol).divide(total, SCALE, RoundingMode.HALF_UP);
    }

    /** 指定一侧、中间价 ±pct 内可成交的基础币总量（流动性厚度，depth@pct）。 */
    public static BigDecimal depthWithin(DepthEvent depth, Side side, BigDecimal pct) {
        if (depth == null || side == null || pct == null || pct.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        BigDecimal mid = depth.midPrice();
        if (mid == null || mid.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        if (side == Side.BUY) {
            // 买单吃 asks：mid .. mid*(1+pct)
            return sumQtyWithinPrice(depth.getAsks(), null, mid.multiply(BigDecimal.ONE.add(pct)));
        }
        // 卖单吃 bids：mid*(1-pct) .. mid
        return sumQtyWithinPrice(depth.getBids(), mid.multiply(BigDecimal.ONE.subtract(pct)), null);
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    /** BUY: (avg-mid)/mid（买贵为正）；SELL: (mid-avg)/mid（卖便宜为正）。 */
    private static BigDecimal slippage(Side side, BigDecimal avg, BigDecimal mid) {
        BigDecimal diff = side == Side.BUY ? avg.subtract(mid) : mid.subtract(avg);
        return diff.divide(mid, SCALE, RoundingMode.HALF_UP);
    }

    /** 统计价位在 [minPrice, maxPrice]（null 表示无界）内档位的数量之和。 */
    private static BigDecimal sumQtyWithinPrice(List<OrderBookLevel> levels,
                                                BigDecimal minPrice, BigDecimal maxPrice) {
        BigDecimal sum = BigDecimal.ZERO;
        if (levels == null) {
            return sum;
        }
        for (OrderBookLevel lv : levels) {
            if (lv == null || lv.getPrice() == null || lv.getQuantity() == null
                    || lv.getPrice().signum() <= 0 || lv.getQuantity().signum() <= 0) {
                continue;
            }
            BigDecimal p = lv.getPrice();
            if (minPrice != null && p.compareTo(minPrice) < 0) {
                continue;
            }
            if (maxPrice != null && p.compareTo(maxPrice) > 0) {
                continue;
            }
            sum = sum.add(lv.getQuantity());
        }
        return sum;
    }
}
