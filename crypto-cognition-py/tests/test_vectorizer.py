"""FeatureVectorizer 单元测试"""
from __future__ import annotations

from app.caselib.vectorizer import FeatureVectorizer


def test_dim_is_30():
    v = FeatureVectorizer()
    out = v.build()
    assert len(out) == 30
    assert all(x == 0.0 for x in out)


def test_rsi_normalization():
    v = FeatureVectorizer()
    out = v.build(rsi={"1m": 100.0, "5m": 0.0, "15m": 50.0})
    assert out[0] == 1.0   # 100 → max
    assert out[1] == -1.0  # 0 → min
    assert abs(out[2]) < 0.01  # 50 → middle


def test_regime_one_hot():
    v = FeatureVectorizer()
    out = v.build(regime="crisis")
    assert out[17] == 1.0  # crisis at index 14+3
    # other regime indices should be 0
    assert out[14] == 0
    assert out[15] == 0
    assert out[16] == 0


def test_z_score_clip():
    v = FeatureVectorizer()
    out = v.build(vol_zscore={"1m": 10.0})
    assert out[6] == 1.0  # clipped to 3, then /3 = 1.0
    out = v.build(vol_zscore={"1m": -10.0})
    assert out[6] == -1.0


def test_none_values_zero_out():
    v = FeatureVectorizer()
    out = v.build(rsi={"1m": None, "5m": float("nan")})
    assert out[0] == 0.0
    assert out[1] == 0.0


def test_return_normalization():
    v = FeatureVectorizer()
    out = v.build(price_return={"1m": 0.05, "5m": -0.10, "15m": 0.20})
    assert abs(out[8] - 0.5) < 0.01    # 0.05 / 0.10 = 0.5
    assert out[9] == -1.0              # -0.10 → -1.0
    assert out[10] == 1.0              # 0.20 clipped to 0.10 → 1.0
