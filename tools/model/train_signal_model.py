"""
Signal Model 训练与 JSON 工件导出脚本。

默认流程:
  1. 优先从 ClickHouse ads_feature_snapshot_1m + dws_kline_1m 生成真实历史训练样本
  2. 样本不足时仅在显式 --fallback-synthetic 下使用 synthetic 数据
  3. 采用带时间隔离区的顺序切分训练可直接部署的逻辑回归模型
  4. 导出 signal_model.json 和 model_registry_manifest.json

输出文件默认位于:
  - crypto-api-service/src/main/resources/models/signal_model.json
  - crypto-api-service/src/main/resources/models/model_registry_manifest.json

示例:
  python tools/model/train_signal_model.py --source clickhouse --symbols BTC-USDT,ETH-USDT --horizon-minutes 30
  python tools/model/train_signal_model.py --source synthetic --samples 10000
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import json
import os
import pathlib
from collections.abc import Iterable
from dataclasses import dataclass
from datetime import UTC, datetime
from urllib.parse import urlencode, urlsplit, urlunsplit
from urllib.request import Request, urlopen

import numpy as np
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import accuracy_score, classification_report

FEATURE_PREPROCESSING_VERSION = "signal-feature-preprocess"
FEATURE_SPEC = (
    "rsi14|macdRatio=(ema12-ema26)/close|realizedVolatility20=log-return-stddev-ddof0|"
    "trendBias|window=120|closed=exclusive-period-end|timezone=UTC"
    "|candles=decimal8-half-up|features=rsi4,macd6,vol8,ratio10,volatility10"
    "|identity=technical-feature-identity-v2"
)
FEATURE_SPEC_DIGEST = hashlib.sha256(FEATURE_SPEC.encode("utf-8")).hexdigest()
FEATURE_NAMES = [
    "normalizedRsi",
    "normalizedMacdRatio",
    "normalizedRealizedVolatility",
    "trendBias",
]
DEFAULT_SYMBOLS = ["BTC-USDT", "ETH-USDT", "BNB-USDT", "SOL-USDT"]


@dataclass(frozen=True)
class TrainingDataset:
    features: np.ndarray
    labels: np.ndarray
    timestamps: np.ndarray
    metadata: dict


def sigmoid(value: np.ndarray) -> np.ndarray:
    values = np.asarray(value, dtype=np.float64)
    result = np.empty_like(values, dtype=np.float64)
    positive = values >= 0
    result[positive] = 1.0 / (1.0 + np.exp(-values[positive]))
    negative_values = values[~positive]
    exp_values = np.exp(negative_values)
    result[~positive] = exp_values / (1.0 + exp_values)
    return result


def trend_to_bias(values: Iterable[str]) -> np.ndarray:
    bullish = {"BULLISH", "UP", "LONG", "BUY", "上涨", "多头"}
    bearish = {"BEARISH", "DOWN", "SHORT", "SELL", "下跌", "空头"}
    neutral = {"NEUTRAL", "FLAT", "SIDEWAYS", "中性", "横盘"}
    result = []
    for value in values:
        normalized = str(value or "").strip().upper()
        if normalized in bullish:
            result.append(0.5)
        elif normalized in bearish:
            result.append(-0.5)
        elif normalized in neutral:
            result.append(0.0)
        else:
            raise ValueError("trend contains an unknown category")
    return np.asarray(result, dtype=np.float64)


def normalize_features(
    rsi: np.ndarray,
    macd_ratio: np.ndarray,
    realized_volatility: np.ndarray,
    trend: Iterable[str],
) -> np.ndarray:
    for name, values in (
        ("rsi14", rsi),
        ("macdRatio", macd_ratio),
        ("realizedVolatility20", realized_volatility),
    ):
        if not np.isfinite(values).all():
            raise ValueError(f"{name} contains non-finite values")
    if (rsi < 0).any() or (rsi > 100).any():
        raise ValueError("rsi14 is outside [0, 100]")
    if (realized_volatility < 0).any():
        raise ValueError("realizedVolatility20 must be non-negative")
    normalized_rsi = sigmoid((rsi.astype(np.float64) - 50.0) / 20.0)
    normalized_macd_ratio = np.tanh(macd_ratio.astype(np.float64) / 0.005)
    normalized_realized_volatility = 1.0 - 1.0 / (
        1.0 + realized_volatility.astype(np.float64) / 0.02
    )
    trend_bias = trend_to_bias(trend)
    return np.column_stack(
        [
            normalized_rsi,
            normalized_macd_ratio,
            normalized_realized_volatility,
            trend_bias,
        ]
    ).astype(np.float64)


def generate_synthetic_training_data(n_samples: int = 10000, seed: int = 42) -> TrainingDataset:
    rng = np.random.RandomState(seed)

    rsi_raw = rng.normal(50, 15, n_samples).clip(5, 95)
    macd_ratio_raw = rng.normal(0, 0.008, n_samples)
    realized_volatility_raw = rng.exponential(0.02, n_samples).clip(0.001, 0.2)
    trend_raw = rng.choice(["BULLISH", "BEARISH", "NEUTRAL"], n_samples, p=[0.35, 0.30, 0.35])

    features = normalize_features(rsi_raw, macd_ratio_raw, realized_volatility_raw, trend_raw)
    signal = 0.9 * features[:, 1] + 0.6 * features[:, 0] - 0.3 * features[:, 2] + features[:, 3]
    noise = rng.normal(0, 0.3, n_samples)
    prob = sigmoid(signal + noise)
    labels = (prob > 0.5).astype(int)

    return TrainingDataset(
        features=features,
        labels=labels,
        timestamps=np.arange(n_samples, dtype=np.int64),
        metadata={
            "source": "synthetic",
            "trainingDataset": "synthetic://signal-model/bootstrap",
            "trainingWindow": f"synthetic-samples-{n_samples}",
            "featureVersion": "technical-1m",
            "featurePreprocessingVersion": FEATURE_PREPROCESSING_VERSION,
            "featureSpecDigest": FEATURE_SPEC_DIGEST,
            "sampleCount": int(n_samples),
            "labelRule": "simulated-direction",
            "promotionEligible": False,
        },
    )


def sanitize_identifier(value: str, allowed: set[str]) -> str:
    normalized = str(value or "").strip()
    if normalized not in allowed:
        raise ValueError(f"Unsupported value: {value}")
    return normalized


def sanitize_symbols(symbols: str) -> list[str]:
    values = [item.strip().upper() for item in str(symbols or "").split(",") if item.strip()]
    safe = []
    for value in values:
        if not value.replace("-", "").replace("_", "").isalnum():
            raise ValueError(f"Unsafe symbol: {value}")
        safe.append(value.replace("_", "-"))
    return safe or DEFAULT_SYMBOLS


def quote_clickhouse_string(value: str) -> str:
    return "'" + str(value).replace("\\", "\\\\").replace("'", "\\'") + "'"


def validate_clickhouse_base_url(base_url: str) -> str:
    """在发起请求前校验训练操作者提供的 ClickHouse 地址。

    训练脚本会处理数据库凭据，也可能被自动化任务调用。显式主机白名单可以避免
    恶意或误配置的 ``--clickhouse-url`` 变成 SSRF 入口，同时通过
    ``MODEL_TRAIN_ALLOWED_HOSTS`` 保留托管环境的扩展能力。
    """
    try:
        parsed = urlsplit(str(base_url).strip())
        hostname = (parsed.hostname or "").lower()
        port = parsed.port
    except ValueError as exc:
        raise ValueError("Invalid ClickHouse URL") from exc
    if parsed.scheme.lower() not in {"http", "https"} or not hostname:
        raise ValueError("ClickHouse URL must use http or https and include a host")
    if parsed.username is not None or parsed.password is not None:
        raise ValueError("ClickHouse URL must not contain embedded credentials")
    if parsed.query or parsed.fragment:
        raise ValueError("ClickHouse URL must not contain query or fragment components")
    if port is not None and not 1 <= port <= 65535:
        raise ValueError("ClickHouse URL port must be between 1 and 65535")
    configured_hosts = os.getenv("MODEL_TRAIN_ALLOWED_HOSTS", "localhost,127.0.0.1,::1,clickhouse")
    allowed_hosts = {
        item.strip().lower().strip("[]") for item in configured_hosts.split(",") if item.strip()
    }
    if hostname not in allowed_hosts:
        raise ValueError(
            f"ClickHouse URL host {hostname!r} is not allowlisted; "
            "set MODEL_TRAIN_ALLOWED_HOSTS explicitly for managed endpoints"
        )
    return urlunsplit((parsed.scheme.lower(), parsed.netloc, parsed.path.rstrip("/"), "", ""))


def clickhouse_query_json_each_row(
    base_url: str,
    database: str,
    query: str,
    user: str | None = None,
    password: str | None = None,
    timeout: int = 30,
) -> list[dict]:
    base_url = validate_clickhouse_base_url(base_url)
    params = {"database": database, "default_format": "JSONEachRow"}
    url = base_url.rstrip("/") + "/?" + urlencode(params)
    headers = {"Content-Type": "text/plain; charset=utf-8"}
    if user or password:
        credentials = f"{user or 'default'}:{password or ''}".encode()
        headers["Authorization"] = "Basic " + base64.b64encode(credentials).decode("ascii")
    request = Request(
        url,
        data=query.encode("utf-8"),
        method="POST",
        headers=headers,
    )
    with urlopen(request, timeout=timeout) as response:
        payload = response.read().decode("utf-8")
    rows = []
    for line in payload.splitlines():
        if line.strip():
            rows.append(json.loads(line))
    return rows


def load_clickhouse_training_data(args: argparse.Namespace) -> TrainingDataset:
    # 首个可部署工件严格绑定在线特征契约：已收盘的 1 分钟快照和固定 30 分钟标签窗口。
    # 接受其他周期或窗口会生成在线引擎必然拒绝的工件，因此应在训练入口尽早失败。
    timeframe = sanitize_identifier(args.timeframe, {"1m"})
    symbols = sanitize_symbols(args.symbols)
    symbol_expr = ",".join(quote_clickhouse_string(symbol) for symbol in symbols)
    horizon = int(args.horizon_minutes)
    if horizon != 30:
        raise ValueError("The initial signal model requires a 30-minute label horizon")
    lookback_days = max(1, min(int(args.lookback_days), 180))
    processing_delay_ms = int(args.feature_processing_delay_ms)
    if processing_delay_ms < 0:
        raise ValueError("Feature processing delay must not be negative")
    limit = max(100, min(int(args.limit), 500_000))
    neutral_bps = max(0.0, float(args.neutral_bps))
    regime_vol_threshold = max(0.0, float(args.regime_vol_threshold))
    regime_trend_threshold = max(0.0, float(args.regime_trend_threshold))
    if args.regime_aware_labels:
        regime_expr = (
            "multiIf("
            f"realized_volatility_20 >= {regime_vol_threshold}, 'HIGH_VOL', "
            f"abs(macd_ratio) >= {regime_trend_threshold}, 'TRENDING', "
            "'NORMAL')"
        )
        threshold_expr = (
            "multiIf("
            f"realized_volatility_20 >= {regime_vol_threshold}, {neutral_bps * 2.0}, "
            f"abs(macd_ratio) >= {regime_trend_threshold}, {max(neutral_bps * 0.75, 0.0)}, "
            f"{neutral_bps})"
        )
    else:
        regime_expr = "'STATIC'"
        threshold_expr = str(neutral_bps)

    kline_table = "dws_kline_1m"

    query = f"""
WITH published_observations AS (
    SELECT std_symbol, timeframe, ts, feature_version, rsi, macd_ratio,
           realized_volatility_20, trend, source_window_start, source_window_end,
           closed_at, lookback_bars, feature_spec_digest, source_revisions,
           feature_set_hash, fact_id,
           min(greatest(available_at, first_acknowledged)) AS confirmed_at
    FROM v_ads_feature_observations
    WHERE timeframe = {quote_clickhouse_string(timeframe)}
      AND std_symbol IN ({symbol_expr})
      AND ts >= now() - INTERVAL {lookback_days} DAY
      AND ifNull(published, 0) = 1
      AND feature_spec_digest = {quote_clickhouse_string(FEATURE_SPEC_DIGEST)}
    GROUP BY ALL
),
decision_times AS (
    SELECT DISTINCT std_symbol, timeframe, ts, feature_version,
           toStartOfMinute(confirmed_at, 'UTC') + INTERVAL 1 MINUTE AS decisionTs
    FROM published_observations
),
available_at_decision AS (
    SELECT facts.*, decisions.decisionTs,
           maxForEach(source_revisions) OVER (
               PARTITION BY facts.std_symbol, facts.timeframe, facts.ts,
                            facts.feature_version, decisions.decisionTs) AS required_revisions
    FROM published_observations AS facts
    INNER JOIN decision_times AS decisions
      USING (std_symbol, timeframe, ts, feature_version)
    WHERE facts.confirmed_at <= decisions.decisionTs
),
converged_snapshots AS (
    SELECT std_symbol, timeframe, ts, feature_version, decisionTs,
           argMinIf(tuple(rsi, macd_ratio, realized_volatility_20, trend,
                          source_window_start, source_window_end, closed_at,
                          lookback_bars, feature_spec_digest, fact_id),
                    confirmed_at, source_revisions = required_revisions) AS payload,
           minIf(confirmed_at, source_revisions = required_revisions) AS selected_confirmed_at
    FROM available_at_decision
    GROUP BY std_symbol, timeframe, ts, feature_version, decisionTs, required_revisions
    HAVING throwIf(countIf(source_revisions = required_revisions) = 0,
                   'Training inputs require a converged revision') = 0
       AND throwIf(uniqExactIf(feature_set_hash, source_revisions = required_revisions) > 1,
                   'Training inputs contain conflicting measurements') = 0
),
decision_features AS (
    SELECT std_symbol, timeframe, ts, feature_version, decisionTs, selected_confirmed_at AS confirmed_at,
           tupleElement(payload, 1) AS rsi,
           tupleElement(payload, 2) AS macd_ratio,
           tupleElement(payload, 3) AS realized_volatility_20,
           tupleElement(payload, 4) AS trend,
           tupleElement(payload, 5) AS source_window_start,
           tupleElement(payload, 6) AS source_window_end,
           tupleElement(payload, 7) AS closed_at,
           tupleElement(payload, 8) AS lookback_bars,
           tupleElement(payload, 9) AS feature_spec_digest,
           tupleElement(payload, 10) AS fact_id
    FROM converged_snapshots
    WHERE confirmed_at >= closed_at
      AND dateDiff('millisecond', ts, decisionTs) <= 60000 + {processing_delay_ms}
      AND source_window_start < source_window_end
      AND source_window_end <= closed_at
      AND ts <= closed_at
      AND lookback_bars = 120
      AND macd_ratio IS NOT NULL
      AND realized_volatility_20 IS NOT NULL
    ORDER BY ts DESC, confirmed_at DESC, feature_version DESC, fact_id DESC
    LIMIT 1 BY std_symbol, timeframe, decisionTs
),
klines AS (
    SELECT std_symbol, open_time, open
    FROM {kline_table} FINAL
    WHERE std_symbol IN ({symbol_expr})
      AND open_time >= now() - INTERVAL {lookback_days} DAY
      AND close_time <= now()
)
SELECT *
FROM (
    SELECT
        f.std_symbol AS stdSymbol,
        f.timeframe AS timeframe,
        f.ts AS featureTs,
        f.decisionTs AS decisionTs,
        exit.open_time AS labelEndTs,
        toFloat64(f.rsi) AS rsi,
        toFloat64(f.macd_ratio) AS macd_ratio,
        toFloat64(f.realized_volatility_20) AS realized_volatility_20,
        f.trend AS trend,
        f.feature_version AS featureVersion,
        f.feature_spec_digest AS featureSpecDigest,
        toFloat64(entry.open) AS entryPrice,
        toFloat64(exit.open) AS exitPrice,
        ((exitPrice - entryPrice) / entryPrice) * 10000.0 AS returnBps,
        {regime_expr} AS marketRegime,
        {threshold_expr} AS labelNeutralBps,
        if(returnBps > labelNeutralBps, 1, if(returnBps < -labelNeutralBps, 0, -1)) AS label
    FROM decision_features f
    INNER JOIN klines entry
        ON f.std_symbol = entry.std_symbol
        AND f.decisionTs = entry.open_time
    INNER JOIN klines exit
        ON f.std_symbol = exit.std_symbol
        AND exit.open_time = f.decisionTs + INTERVAL {horizon} MINUTE
    WHERE entry.open > 0
      AND exit.open > 0
)
WHERE label >= 0
ORDER BY decisionTs DESC, stdSymbol, timeframe
LIMIT {limit}
SETTINGS optimize_move_to_prewhere_if_final = 0
FORMAT JSONEachRow
"""
    rows = clickhouse_query_json_each_row(
        args.clickhouse_url,
        args.database,
        query,
        user=args.clickhouse_user,
        password=args.clickhouse_password,
        timeout=args.clickhouse_timeout,
    )
    if not rows:
        raise RuntimeError("ClickHouse returned no labeled training samples")

    # 决策时点用于时间切分，同一时点的交易对保持稳定顺序。
    rows.sort(key=lambda row: (str(row["decisionTs"]), row["stdSymbol"], row["timeframe"]))

    rsi = np.asarray([float(row["rsi"]) for row in rows], dtype=np.float64)
    macd_ratio = np.asarray([float(row["macd_ratio"]) for row in rows], dtype=np.float64)
    realized_volatility = np.asarray(
        [float(row["realized_volatility_20"]) for row in rows], dtype=np.float64
    )
    trend = [row.get("trend") for row in rows]
    labels = np.asarray([int(row["label"]) for row in rows], dtype=int)
    features = normalize_features(rsi, macd_ratio, realized_volatility, trend)
    feature_versions = sorted(
        {str(row.get("featureVersion") or "") for row in rows if row.get("featureVersion")}
    )
    regime_distribution: dict[str, int] = {}
    for row in rows:
        regime = str(row.get("marketRegime") or "UNKNOWN")
        regime_distribution[regime] = regime_distribution.get(regime, 0) + 1
    first_ts = rows[0]["decisionTs"]
    last_ts = rows[-1]["decisionTs"]

    return TrainingDataset(
        features=features,
        labels=labels,
        timestamps=np.asarray([str(row["decisionTs"]) for row in rows]),
        metadata={
            "source": "clickhouse",
            "trainingDataset": (
                f"clickhouse://{args.database}/ads_feature_snapshot_1m+{kline_table}"
                f"?symbols={','.join(symbols)}&timeframe={timeframe}&horizon={horizon}m"
                "&sampling=next-minute-open-after-availability"
            ),
            "trainingWindow": f"{first_ts}..{last_ts}",
            "featureVersion": ",".join(feature_versions) or "unknown",
            "featurePreprocessingVersion": FEATURE_PREPROCESSING_VERSION,
            "featureSpecDigest": FEATURE_SPEC_DIGEST,
            "sampleCount": int(len(rows)),
            "symbols": symbols,
            "timeframe": timeframe,
            "horizonMinutes": horizon,
            "lookbackDays": lookback_days,
            "featureProcessingDelayMs": processing_delay_ms,
            "neutralBps": neutral_bps,
            "regimeAwareLabels": bool(args.regime_aware_labels),
            "regimeVolThreshold": regime_vol_threshold,
            "regimeTrendThreshold": regime_trend_threshold,
            "regimeDistribution": regime_distribution,
            "decisionTimeRule": "NEXT_MINUTE_AFTER_CONFIRMED_PUBLICATION_WITH_ASOF_REVISION_CONVERGENCE",
            "entryPriceRule": "DECISION_BAR_OPEN",
            "exitPriceRule": "HORIZON_BAR_OPEN",
            "sampleIdentity": ["stdSymbol", "timeframe", "decisionTs"],
            "labelRule": "regime-aware-next-open-return-bps"
            if args.regime_aware_labels
            else "next-open-return-bps",
        },
    )


def resolve_training_dataset(args: argparse.Namespace) -> TrainingDataset:
    if args.source == "synthetic":
        return generate_synthetic_training_data(args.samples, args.seed)

    if args.source in {"auto", "clickhouse"}:
        try:
            dataset = load_clickhouse_training_data(args)
            if dataset.features.shape[0] < args.min_samples:
                raise RuntimeError(
                    f"ClickHouse sample count {dataset.features.shape[0]} is below --min-samples {args.min_samples}"
                )
            return dataset
        except Exception as exc:
            if not args.fallback_synthetic:
                raise
            print(f"\nClickHouse 训练样本不可用，自动回退 synthetic: {exc}")
    return generate_synthetic_training_data(args.samples, args.seed)


def train_deployment_model(x_train, y_train, seed: int) -> LogisticRegression:
    """训练与线上 JSON 产物完全同构的线性模型。"""
    model = LogisticRegression(
        solver="lbfgs",
        class_weight="balanced",
        max_iter=2000,
        random_state=seed,
    )
    model.fit(x_train, y_train)
    return model


def split_dataset(dataset: TrainingDataset, seed: int | None = None):
    """按时间顺序切分，并在训练集与测试集之间清除标签窗口重叠样本。"""
    del seed  # 保留旧调用签名；时间序列切分不允许随机种子改变样本顺序。
    sample_count = len(dataset.labels)
    if sample_count < 10:
        raise ValueError("At least 10 chronological samples are required")

    timestamps = np.asarray(dataset.timestamps)
    unique_timestamps = np.unique(timestamps)
    if len(unique_timestamps) < 10:
        raise ValueError("At least 10 distinct timestamps are required")

    test_group_start = max(1, int(len(unique_timestamps) * 0.8))
    horizon_minutes = int(dataset.metadata.get("horizonMinutes", 1) or 1)
    timeframe_minutes = _timeframe_minutes(dataset.metadata.get("timeframe", "1m"))
    purge_groups = max(1, int(np.ceil(horizon_minutes / timeframe_minutes)))
    train_last_group = test_group_start - purge_groups - 1
    if train_last_group < 1 or test_group_start >= len(unique_timestamps):
        raise ValueError("Dataset is too small for chronological purged split")

    train_end_timestamp = unique_timestamps[train_last_group]
    test_start_timestamp = unique_timestamps[test_group_start]
    train_mask = timestamps <= train_end_timestamp
    test_mask = timestamps >= test_start_timestamp
    x_train = dataset.features[train_mask]
    y_train = dataset.labels[train_mask]
    x_test = dataset.features[test_mask]
    y_test = dataset.labels[test_mask]
    if len(np.unique(y_train)) < 2 or len(np.unique(y_test)) < 2:
        raise ValueError("Chronological train/test partitions must both contain two classes")

    dataset.metadata["validation"] = {
        "method": "CHRONOLOGICAL_PURGED_HOLDOUT",
        "trainSamples": int(len(x_train)),
        "purgedTimeGroups": int(purge_groups),
        "testSamples": int(len(x_test)),
        "trainEndTimestamp": str(train_end_timestamp),
        "testStartTimestamp": str(test_start_timestamp),
    }
    return x_train, x_test, y_train, y_test


def _timeframe_minutes(value: str) -> int:
    normalized = str(value or "1m").strip().lower()
    if normalized.endswith("m"):
        return max(1, int(normalized[:-1]))
    if normalized.endswith("h"):
        return max(1, int(normalized[:-1]) * 60)
    raise ValueError(f"Unsupported training timeframe: {value}")


def model_metrics(model: LogisticRegression, x_train, y_train, x_test, y_test) -> dict:
    y_pred = model.predict(x_test)
    accuracy = accuracy_score(y_test, y_pred)
    report = classification_report(
        y_test, y_pred, target_names=["DOWN", "UP"], output_dict=True, zero_division=0
    )
    print("\n=== 可部署逻辑回归模型评估 ===")
    print(f"  准确率: {accuracy:.4f}")
    print(f"  模型系数: {dict(zip(FEATURE_NAMES, model.coef_[0].tolist(), strict=True))}")
    print(classification_report(y_test, y_pred, target_names=["DOWN", "UP"], zero_division=0))
    return {
        "algorithm": "LOGISTIC_REGRESSION_JSON",
        "trainSamples": int(len(x_train)),
        "testSamples": int(len(x_test)),
        "accuracy": round(float(accuracy), 4),
        "downPrecision": round(float(report["DOWN"]["precision"]), 4),
        "upPrecision": round(float(report["UP"]["precision"]), 4),
        "downRecall": round(float(report["DOWN"]["recall"]), 4),
        "upRecall": round(float(report["UP"]["recall"]), 4),
        "validationMethod": "CHRONOLOGICAL_PURGED_HOLDOUT",
    }


def export_model_json(
    model: LogisticRegression,
    output_path: pathlib.Path,
    model_version: str,
    metrics: dict,
    dataset_metadata: dict,
) -> dict:
    coefficients = model.coef_[0].astype(float).tolist()
    absolute_coefficients = [abs(value) for value in coefficients]
    total = sum(absolute_coefficients)
    normalized = (
        [value / total for value in absolute_coefficients]
        if total > 0
        else [0.25] * len(FEATURE_NAMES)
    )

    weights_data = {
        "version": model_version,
        "modelFamily": "logistic_regression",
        "positiveLabel": "UP",
        "negativeLabel": "DOWN",
        "labelDefinition": "1=UP, 0=DOWN; neutral samples excluded",
        "featurePreprocessingVersion": FEATURE_PREPROCESSING_VERSION,
        "featureSpecDigest": FEATURE_SPEC_DIGEST,
        "featureNames": FEATURE_NAMES,
        "featureImportances": {
            name: round(float(value), 6)
            for name, value in zip(FEATURE_NAMES, normalized, strict=True)
        },
        "normalizedWeights": {
            name: round(float(weight), 6)
            for name, weight in zip(FEATURE_NAMES, normalized, strict=True)
        },
        "linearWeights": {
            name: float(coefficient)
            for name, coefficient in zip(FEATURE_NAMES, coefficients, strict=True)
        },
        "bias": float(model.intercept_[0]),
        "metadata": {
            # 训练产物默认仍处于 TRAINED，必须经过独立验证与审批后才允许在线推断。
            "source": dataset_metadata.get("source", "unknown"),
            "promotionEligible": False,
            "lifecycleStatus": "TRAINED",
            "deploymentModelFamily": "LOGISTIC_REGRESSION_JSON",
            "deployedModelMetrics": metrics,
            "dataset": dataset_metadata,
            "generatedAt": datetime.now(UTC).isoformat(),
        },
    }

    output_path.parent.mkdir(parents=True, exist_ok=True)
    output_path.write_text(json.dumps(weights_data, indent=2, ensure_ascii=False), encoding="utf-8")
    print(f"\n模型 JSON 已导出: {output_path}")
    return weights_data


def deployed_model_metrics(model_data: dict, x_train, y_train, x_test, y_test) -> dict:
    """独立复算真正写入 JSON 的逻辑回归模型指标。"""
    weights = np.asarray(
        [model_data["linearWeights"][name] for name in FEATURE_NAMES],
        dtype=np.float64,
    )
    bias = float(model_data["bias"])
    scores = sigmoid(np.matmul(x_test.astype(np.float64), weights) + bias)
    predictions = (scores >= 0.5).astype(int)
    accuracy = accuracy_score(y_test, predictions)
    report = classification_report(
        y_test,
        predictions,
        target_names=["DOWN", "UP"],
        output_dict=True,
        zero_division=0,
    )
    print("\n=== 部署 JSON 线性模型评估 ===")
    print(f"  准确率: {accuracy:.4f}")
    print(classification_report(y_test, predictions, target_names=["DOWN", "UP"], zero_division=0))
    return {
        "algorithm": "LOGISTIC_REGRESSION_JSON",
        "trainSamples": int(len(x_train)),
        "testSamples": int(len(x_test)),
        "accuracy": round(float(accuracy), 4),
        "downPrecision": round(float(report["DOWN"]["precision"]), 4),
        "upPrecision": round(float(report["UP"]["precision"]), 4),
        "downRecall": round(float(report["DOWN"]["recall"]), 4),
        "upRecall": round(float(report["UP"]["recall"]), 4),
    }


def sha256_file(path: pathlib.Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def write_registry_manifest(
    output_path: pathlib.Path,
    args: argparse.Namespace,
    dataset_metadata: dict,
    model_path: pathlib.Path,
    metrics: dict,
) -> dict:
    manifest = {
        "role": args.role,
        "modelName": args.model_name,
        "modelVersion": args.model_version,
        "modelFamily": "logistic_regression",
        "positiveLabel": "UP",
        "featureVersion": dataset_metadata.get("featureVersion", "unknown"),
        "featurePreprocessingVersion": dataset_metadata.get(
            "featurePreprocessingVersion",
            FEATURE_PREPROCESSING_VERSION,
        ),
        "featureSpecDigest": dataset_metadata.get("featureSpecDigest", FEATURE_SPEC_DIGEST),
        "trainingWindow": dataset_metadata.get("trainingWindow", ""),
        "trainingDataset": dataset_metadata.get("trainingDataset", ""),
        "status": "BOOTSTRAP" if dataset_metadata.get("source") == "synthetic" else "TRAINED",
        "registeredBy": args.registered_by,
        "artifacts": {
            # 清单随工件一起移动，不能写入开发机的绝对路径。
            "model": model_path.name,
            "modelSha256": sha256_file(model_path),
        },
        "metrics": metrics,
        "validation": dataset_metadata.get("validation", {}),
        "dataset": dataset_metadata,
        "generatedAt": datetime.now(UTC).isoformat(),
    }
    output_path.write_text(json.dumps(manifest, indent=2, ensure_ascii=False), encoding="utf-8")
    print(f"Registry manifest 已导出: {output_path}")
    return manifest


def parse_args() -> argparse.Namespace:
    repo_root = pathlib.Path(__file__).resolve().parents[2]
    default_output = repo_root / "crypto-api-service" / "src" / "main" / "resources" / "models"

    parser = argparse.ArgumentParser(
        description="Train signal model and export JSON/registry artifacts."
    )
    parser.add_argument(
        "--source", choices=["auto", "clickhouse", "synthetic"], default="clickhouse"
    )
    parser.add_argument(
        "--clickhouse-url",
        default=os.getenv("CLICKHOUSE_HTTP_URL", "http://localhost:8123"),
    )
    parser.add_argument("--database", default=os.getenv("CLICKHOUSE_DATABASE", "crypto_data"))
    parser.add_argument("--clickhouse-user", default=os.getenv("CLICKHOUSE_USER"))
    parser.add_argument("--clickhouse-password", default=os.getenv("CLICKHOUSE_PASSWORD"))
    parser.add_argument("--clickhouse-timeout", type=int, default=30)
    parser.add_argument(
        "--symbols", default=os.getenv("MODEL_TRAIN_SYMBOLS", ",".join(DEFAULT_SYMBOLS))
    )
    parser.add_argument(
        "--timeframe",
        choices=["1m"],
        default=os.getenv("MODEL_TRAIN_TIMEFRAME", "1m"),
        help="Feature timeframe. The initial artifact supports closed 1-minute snapshots only.",
    )
    parser.add_argument(
        "--lookback-days",
        type=int,
        default=int(os.getenv("MODEL_TRAIN_LOOKBACK_DAYS", "30")),
    )
    parser.add_argument(
        "--horizon-minutes",
        type=int,
        choices=[30],
        default=int(os.getenv("MODEL_TRAIN_HORIZON_MINUTES", "30")),
        help="Future-return label horizon. Fixed at 30 minutes for the initial artifact.",
    )
    parser.add_argument(
        "--feature-processing-delay-ms",
        type=int,
        default=int(os.getenv("MODEL_TRAIN_FEATURE_PROCESSING_DELAY_MS", "120000")),
        help="Maximum feature age is one candle period plus this processing delay; match the online policy.",
    )
    parser.add_argument(
        "--neutral-bps",
        type=float,
        default=float(os.getenv("MODEL_TRAIN_NEUTRAL_BPS", "5")),
    )
    parser.add_argument(
        "--regime-aware-labels",
        action=argparse.BooleanOptionalAction,
        default=os.getenv("MODEL_TRAIN_REGIME_AWARE_LABELS", "true").lower() != "false",
    )
    parser.add_argument(
        "--regime-vol-threshold",
        type=float,
        default=float(os.getenv("MODEL_TRAIN_REGIME_VOL_THRESHOLD", "0.04")),
    )
    parser.add_argument(
        "--regime-trend-threshold",
        type=float,
        default=float(os.getenv("MODEL_TRAIN_REGIME_TREND_THRESHOLD", "0.002")),
    )
    parser.add_argument("--limit", type=int, default=int(os.getenv("MODEL_TRAIN_LIMIT", "50000")))
    parser.add_argument(
        "--min-samples",
        type=int,
        default=int(os.getenv("MODEL_TRAIN_MIN_SAMPLES", "1000")),
    )
    parser.add_argument("--samples", type=int, default=10000, help="Synthetic sample count.")
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument(
        "--fallback-synthetic", action=argparse.BooleanOptionalAction, default=False
    )
    parser.add_argument("--output-dir", type=pathlib.Path, default=default_output)
    parser.add_argument("--model-name", default=os.getenv("MODEL_TRAIN_NAME", "linear-candidate"))
    parser.add_argument("--role", default=os.getenv("MODEL_TRAIN_ROLE", "canary"))
    parser.add_argument(
        "--model-version",
        default=os.getenv("MODEL_TRAIN_VERSION", "linear-candidate-2026-08"),
    )
    parser.add_argument(
        "--registered-by",
        default=os.getenv("MODEL_TRAIN_REGISTERED_BY", "training-script"),
    )
    return parser.parse_args()


def main() -> None:
    args = parse_args()
    dataset = resolve_training_dataset(args)
    x_train, x_test, y_train, y_test = split_dataset(dataset, args.seed)

    print("=== 训练数据 ===")
    print(f"  来源: {dataset.metadata['source']}")
    print(f"  样本数: {len(dataset.labels)}")
    print(
        f"  标签分布: UP={int(dataset.labels.sum())}, DOWN={int(len(dataset.labels) - dataset.labels.sum())}"
    )
    print(f"  训练窗口: {dataset.metadata.get('trainingWindow')}")

    model = train_deployment_model(x_train, y_train, args.seed)
    metrics = model_metrics(model, x_train, y_train, x_test, y_test)

    output_dir = args.output_dir
    model_path = output_dir / "signal_model.json"
    manifest_path = output_dir / "model_registry_manifest.json"

    model_data = export_model_json(
        model,
        model_path,
        args.model_version,
        metrics,
        dataset.metadata,
    )
    exported_metrics = deployed_model_metrics(model_data, x_train, y_train, x_test, y_test)
    if exported_metrics["accuracy"] != metrics["accuracy"]:
        raise RuntimeError("Exported JSON model metrics diverge from trained model")
    metrics = exported_metrics
    model_data["metadata"]["deployedModelMetrics"] = metrics
    output_dir.mkdir(parents=True, exist_ok=True)
    model_path.write_text(json.dumps(model_data, indent=2, ensure_ascii=False), encoding="utf-8")
    print(f"JSON 模型已导出: {model_path}")
    print(f"  权重: {model_data['linearWeights']}")

    write_registry_manifest(
        manifest_path,
        args,
        dataset.metadata,
        model_path,
        metrics,
    )

    print(f"\n训练完成。产物目录: {output_dir}")


if __name__ == "__main__":
    main()
