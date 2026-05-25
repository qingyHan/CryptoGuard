"""FeatureVectorizer — 30 维特征向量构造器

特征分组（与 Java 版 FeatureVectorizer.java 对齐）：
- norm(rsi_1m, rsi_5m, rsi_15m)             3 dim
- norm(macd_hist_1m, _5m, _15m)             3 dim
- vol_zscore_1m, vol_zscore_5m              2 dim
- price_ret_1m, _5m, _15m                   3 dim
- trade_intensity_1m                        1 dim
- spread_to_max_exchange                    1 dim
- onchain_flow_5m_signed                    1 dim
- regime_one_hot(calm/trending/volatile/crisis)  4 dim
- 历史扩展位 (12 reserved)                  12 dim
                                            -----
total                                       30 dim
"""
from __future__ import annotations

import math
from typing import Optional


REGIME_INDEX = {"calm": 0, "trending": 1, "volatile": 2, "crisis": 3}


class FeatureVectorizer:
    """无状态特征向量化器。"""

    DIM = 30

    @staticmethod
    def _norm(v: Optional[float], lo: float, hi: float) -> float:
        """min-max 归一化到 [-1, 1]，越界裁剪"""
        if v is None or math.isnan(v) or math.isinf(v):
            return 0.0
        x = max(lo, min(hi, v))
        return 2.0 * (x - lo) / (hi - lo) - 1.0 if hi > lo else 0.0

    @staticmethod
    def _z(v: Optional[float]) -> float:
        if v is None or math.isnan(v) or math.isinf(v):
            return 0.0
        # 已是 z-score 形态，clip 到 [-3, 3] 再缩到 [-1, 1]
        x = max(-3.0, min(3.0, v))
        return x / 3.0

    @staticmethod
    def _ret(v: Optional[float]) -> float:
        """收益率：±10% 内线性映射到 [-1, 1]"""
        if v is None or math.isnan(v) or math.isinf(v):
            return 0.0
        x = max(-0.10, min(0.10, v))
        return x / 0.10

    def build(
        self,
        rsi: dict[str, float] | None = None,
        macd_hist: dict[str, float] | None = None,
        vol_zscore: dict[str, float] | None = None,
        price_return: dict[str, float] | None = None,
        trade_intensity_1m: Optional[float] = None,
        spread_to_max_exchange: Optional[float] = None,
        onchain_flow_5m_signed: Optional[float] = None,
        regime: Optional[str] = None,
    ) -> list[float]:
        """构造 30 维向量。所有缺失项以 0 填充（不会引入信号偏差）。

        Args:
            rsi: {"1m": ..., "5m": ..., "15m": ...} ∈ [0, 100]
            macd_hist: {"1m", "5m", "15m"} unbounded float
            vol_zscore: {"1m", "5m"} z-score
            price_return: {"1m", "5m", "15m"} ∈ approx [-0.1, 0.1]
            trade_intensity_1m: 每秒成交笔数 z-score
            spread_to_max_exchange: 跨所最大价差 z-score
            onchain_flow_5m_signed: 5min 链上净流入 z-score
            regime: 'calm' / 'trending' / 'volatile' / 'crisis'
        """
        rsi = rsi or {}
        macd_hist = macd_hist or {}
        vol_zscore = vol_zscore or {}
        price_return = price_return or {}

        v = [0.0] * self.DIM
        # RSI 0..100 -> [-1, 1]
        v[0] = self._norm(rsi.get("1m"), 0.0, 100.0)
        v[1] = self._norm(rsi.get("5m"), 0.0, 100.0)
        v[2] = self._norm(rsi.get("15m"), 0.0, 100.0)
        # MACD hist clamp ±5
        v[3] = self._norm(macd_hist.get("1m"), -5.0, 5.0)
        v[4] = self._norm(macd_hist.get("5m"), -5.0, 5.0)
        v[5] = self._norm(macd_hist.get("15m"), -5.0, 5.0)
        # vol z-score
        v[6] = self._z(vol_zscore.get("1m"))
        v[7] = self._z(vol_zscore.get("5m"))
        # returns
        v[8] = self._ret(price_return.get("1m"))
        v[9] = self._ret(price_return.get("5m"))
        v[10] = self._ret(price_return.get("15m"))
        # trade intensity z
        v[11] = self._z(trade_intensity_1m)
        # spread z
        v[12] = self._z(spread_to_max_exchange)
        # onchain
        v[13] = self._z(onchain_flow_5m_signed)
        # regime one-hot
        idx = REGIME_INDEX.get((regime or "").lower())
        if idx is not None:
            v[14 + idx] = 1.0
        # v[18..29] reserved for future expansion
        return v
