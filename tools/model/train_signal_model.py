"""
Signal Model 训练与 ONNX 导出脚本。

默认流程:
  1. 优先从 ClickHouse ads_feature_snapshot_1m + dws_kline_1m 生成真实历史训练样本
  2. 样本不足时可自动回退到 synthetic 数据（生产训练建议使用 --source clickhouse）
  3. 训练 XGBoost 二分类模型
  4. 导出 baseline_weights.json、signal_model.onnx 和 model_registry_manifest.json

输出文件默认位于:
  - crypto-api-service/src/main/resources/models/signal_model.onnx
  - crypto-api-service/src/main/resources/models/baseline_weights.json
  - crypto-api-service/src/main/resources/models/model_registry_manifest.json

示例:
  python tools/model/train_signal_model.py --source clickhouse --symbols BTC-USDT,ETH-USDT
  python tools/model/train_signal_model.py --source synthetic --samples 10000
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import pathlib
from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Iterable
from urllib.parse import urlencode
from urllib.request import Request, urlopen

import numpy as np
import onnx
import xgboost as xgb
from onnx import TensorProto, helper
from sklearn.metrics import accuracy_score, classification_report
from sklearn.model_selection import train_test_split


FEATURE_PREPROCESSING_VERSION = "signal-feature-preprocess-v2"
FEATURE_NAMES = ["normalizedRsi", "normalizedMacd", "normalizedVol", "trendBias"]
DEFAULT_SYMBOLS = ["BTC-USDT", "ETH-USDT", "BNB-USDT", "SOL-USDT"]


@dataclass(frozen=True)
class TrainingDataset:
    features: np.ndarray
    labels: np.ndarray
    metadata: dict


def sigmoid(value: np.ndarray) -> np.ndarray:
    return 1.0 / (1.0 + np.exp(-value))


def trend_to_bias(values: Iterable[str]) -> np.ndarray:
    bullish = {"BULLISH", "UP", "LONG", "BUY", "上涨", "多头"}
    bearish = {"BEARISH", "DOWN", "SHORT", "SELL", "下跌", "空头"}
    result = []
    for value in values:
        normalized = str(value or "").strip().upper()
        if normalized in bullish:
            result.append(0.5)
        elif normalized in bearish:
            result.append(-0.5)
        else:
            result.append(0.0)
    return np.asarray(result, dtype=np.float32)


def normalize_features(
    rsi: np.ndarray, macd: np.ndarray, vol: np.ndarray, trend: Iterable[str]
) -> np.ndarray:
    normalized_rsi = sigmoid((rsi.astype(np.float32) - 50.0) / 20.0)
    normalized_macd = np.tanh(macd.astype(np.float32) / 0.005)
    normalized_vol = 1.0 - 1.0 / (1.0 + np.maximum(vol.astype(np.float32), 0.0) / 0.02)
    trend_bias = trend_to_bias(trend)
    return np.column_stack(
        [normalized_rsi, normalized_macd, normalized_vol, trend_bias]
    ).astype(np.float32)


def generate_synthetic_training_data(
    n_samples: int = 10000, seed: int = 42
) -> TrainingDataset:
    rng = np.random.RandomState(seed)

    rsi_raw = rng.normal(50, 15, n_samples).clip(5, 95)
    macd_raw = rng.normal(0, 0.008, n_samples)
    vol_raw = rng.exponential(0.02, n_samples).clip(0.001, 0.2)
    trend_raw = rng.choice(
        ["BULLISH", "BEARISH", "NEUTRAL"], n_samples, p=[0.35, 0.30, 0.35]
    )

    features = normalize_features(rsi_raw, macd_raw, vol_raw, trend_raw)
    signal = (
        0.9 * features[:, 1]
        + 0.6 * features[:, 0]
        - 0.3 * features[:, 2]
        + features[:, 3]
    )
    noise = rng.normal(0, 0.3, n_samples)
    prob = sigmoid(signal + noise)
    labels = (prob > 0.5).astype(int)

    return TrainingDataset(
        features=features,
        labels=labels,
        metadata={
            "source": "synthetic",
            "trainingDataset": "synthetic://signal-model/bootstrap",
            "trainingWindow": f"synthetic-samples-{n_samples}",
            "featureVersion": "technical-1m-v1",
            "featurePreprocessingVersion": FEATURE_PREPROCESSING_VERSION,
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
    values = [
        item.strip().upper() for item in str(symbols or "").split(",") if item.strip()
    ]
    safe = []
    for value in values:
        if not value.replace("-", "").replace("_", "").isalnum():
            raise ValueError(f"Unsafe symbol: {value}")
        safe.append(value.replace("_", "-"))
    return safe or DEFAULT_SYMBOLS


def quote_clickhouse_string(value: str) -> str:
    return "'" + str(value).replace("\\", "\\\\").replace("'", "\\'") + "'"


def clickhouse_query_json_each_row(
    base_url: str,
    database: str,
    query: str,
    user: str | None = None,
    password: str | None = None,
    timeout: int = 30,
) -> list[dict]:
    params = {"database": database, "default_format": "JSONEachRow"}
    if user:
        params["user"] = user
    if password:
        params["password"] = password
    url = base_url.rstrip("/") + "/?" + urlencode(params)
    request = Request(
        url,
        data=query.encode("utf-8"),
        method="POST",
        headers={"Content-Type": "text/plain; charset=utf-8"},
    )
    with urlopen(request, timeout=timeout) as response:
        payload = response.read().decode("utf-8")
    rows = []
    for line in payload.splitlines():
        if line.strip():
            rows.append(json.loads(line))
    return rows


def load_clickhouse_training_data(args: argparse.Namespace) -> TrainingDataset:
    timeframe = sanitize_identifier(args.timeframe, {"1m", "5m", "15m", "1h"})
    symbols = sanitize_symbols(args.symbols)
    symbol_expr = ",".join(quote_clickhouse_string(symbol) for symbol in symbols)
    horizon = max(1, min(int(args.horizon_minutes), 24 * 60))
    lookback_days = max(1, min(int(args.lookback_days), 180))
    limit = max(100, min(int(args.limit), 500_000))
    neutral_bps = max(0.0, float(args.neutral_bps))
    regime_vol_threshold = max(0.0, float(args.regime_vol_threshold))
    regime_trend_threshold = max(0.0, float(args.regime_trend_threshold))
    if args.regime_aware_labels:
        regime_expr = (
            "multiIf("
            f"vol >= {regime_vol_threshold}, 'HIGH_VOL', "
            f"abs(macd) >= {regime_trend_threshold}, 'TRENDING', "
            "'NORMAL')"
        )
        threshold_expr = (
            "multiIf("
            f"vol >= {regime_vol_threshold}, {neutral_bps * 2.0}, "
            f"abs(macd) >= {regime_trend_threshold}, {max(neutral_bps * 0.75, 0.0)}, "
            f"{neutral_bps})"
        )
    else:
        regime_expr = "'STATIC'"
        threshold_expr = str(neutral_bps)

    kline_table = {
        "1m": "dws_kline_1m",
        "5m": "dws_kline_5m",
        "15m": "dws_kline_15m",
        "1h": "dws_kline_1h",
    }[timeframe]

    query = f"""
SELECT
    *
FROM (
    SELECT
        f.std_symbol AS stdSymbol,
        f.timeframe AS timeframe,
        f.ts AS featureTs,
        toFloat64(f.rsi) AS rsi,
        toFloat64(f.macd) AS macd,
        toFloat64(f.vol) AS vol,
        f.trend AS trend,
        f.feature_version AS featureVersion,
        toFloat64(entry.close) AS entryClose,
        toFloat64(exit.close) AS exitClose,
        ((toFloat64(exit.close) - toFloat64(entry.close)) / toFloat64(entry.close)) * 10000.0 AS returnBps,
        {regime_expr} AS marketRegime,
        {threshold_expr} AS labelNeutralBps,
        if(returnBps > labelNeutralBps, 1, if(returnBps < -labelNeutralBps, 0, -1)) AS label
    FROM ads_feature_snapshot_1m f
    INNER JOIN {kline_table} entry
        ON f.std_symbol = entry.std_symbol
        AND f.ts = entry.open_time
    INNER JOIN {kline_table} exit
        ON f.std_symbol = exit.std_symbol
        AND exit.open_time = f.ts + INTERVAL {horizon} MINUTE
    WHERE f.timeframe = {quote_clickhouse_string(timeframe)}
      AND f.std_symbol IN ({symbol_expr})
      AND f.ts >= now() - INTERVAL {lookback_days} DAY
      AND entry.close > 0
      AND exit.close > 0
)
WHERE label >= 0
ORDER BY featureTs DESC
LIMIT {limit}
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

    rsi = np.asarray([float(row["rsi"]) for row in rows], dtype=np.float32)
    macd = np.asarray([float(row["macd"]) for row in rows], dtype=np.float32)
    vol = np.asarray([float(row["vol"]) for row in rows], dtype=np.float32)
    trend = [row.get("trend") for row in rows]
    labels = np.asarray([int(row["label"]) for row in rows], dtype=int)
    features = normalize_features(rsi, macd, vol, trend)
    feature_versions = sorted(
        {
            str(row.get("featureVersion") or "")
            for row in rows
            if row.get("featureVersion")
        }
    )
    regime_distribution: dict[str, int] = {}
    for row in rows:
        regime = str(row.get("marketRegime") or "UNKNOWN")
        regime_distribution[regime] = regime_distribution.get(regime, 0) + 1
    first_ts = rows[-1].get("featureTs")
    last_ts = rows[0].get("featureTs")

    return TrainingDataset(
        features=features,
        labels=labels,
        metadata={
            "source": "clickhouse",
            "trainingDataset": (
                f"clickhouse://{args.database}/ads_feature_snapshot_1m+{kline_table}"
                f"?symbols={','.join(symbols)}&timeframe={timeframe}&horizon={horizon}m"
            ),
            "trainingWindow": f"{first_ts}..{last_ts}",
            "featureVersion": ",".join(feature_versions) or "unknown",
            "featurePreprocessingVersion": FEATURE_PREPROCESSING_VERSION,
            "sampleCount": int(len(rows)),
            "symbols": symbols,
            "timeframe": timeframe,
            "horizonMinutes": horizon,
            "lookbackDays": lookback_days,
            "neutralBps": neutral_bps,
            "regimeAwareLabels": bool(args.regime_aware_labels),
            "regimeVolThreshold": regime_vol_threshold,
            "regimeTrendThreshold": regime_trend_threshold,
            "regimeDistribution": regime_distribution,
            "labelRule": "regime-aware-future-return-bps"
            if args.regime_aware_labels
            else "future-return-bps",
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


def train_xgboost(X_train, y_train, X_test, y_test, seed: int) -> xgb.XGBClassifier:
    model = xgb.XGBClassifier(
        n_estimators=100,
        max_depth=4,
        learning_rate=0.1,
        objective="binary:logistic",
        eval_metric="logloss",
        random_state=seed,
        n_jobs=max(1, min(4, os.cpu_count() or 1)),
    )
    model.fit(X_train, y_train, eval_set=[(X_test, y_test)], verbose=False)
    return model


def split_dataset(dataset: TrainingDataset, seed: int):
    labels = dataset.labels
    stratify = (
        labels
        if len(set(labels.tolist())) == 2 and min(np.bincount(labels)) >= 2
        else None
    )
    return train_test_split(
        dataset.features, labels, test_size=0.2, random_state=seed, stratify=stratify
    )


def model_metrics(model: xgb.XGBClassifier, X_train, y_train, X_test, y_test) -> dict:
    y_pred = model.predict(X_test)
    accuracy = accuracy_score(y_test, y_pred)
    report = classification_report(
        y_test, y_pred, target_names=["DOWN", "UP"], output_dict=True, zero_division=0
    )
    print("\n=== XGBoost 来源模型评估（不直接部署） ===")
    print(f"  准确率: {accuracy:.4f}")
    print(
        f"  特征重要性: {dict(zip(['rsi', 'macd', 'vol', 'trend'], model.feature_importances_.tolist()))}"
    )
    print(
        classification_report(
            y_test, y_pred, target_names=["DOWN", "UP"], zero_division=0
        )
    )
    return {
        "algorithm": "XGBOOST_SOURCE_MODEL",
        "trainSamples": int(len(X_train)),
        "testSamples": int(len(X_test)),
        "accuracy": round(float(accuracy), 4),
        "downPrecision": round(float(report["DOWN"]["precision"]), 4),
        "upPrecision": round(float(report["UP"]["precision"]), 4),
        "downRecall": round(float(report["DOWN"]["recall"]), 4),
        "upRecall": round(float(report["UP"]["recall"]), 4),
        "nEstimators": int(model.n_estimators),
        "maxDepth": int(model.max_depth),
    }


def export_weights_json(
    model: xgb.XGBClassifier,
    output_path: pathlib.Path,
    model_version: str,
    metrics: dict,
    dataset_metadata: dict,
) -> dict:
    importances = model.feature_importances_.tolist()
    total = sum(importances)
    normalized = [imp / total for imp in importances] if total > 0 else [0.25] * 4

    weights_data = {
        "version": model_version,
        "featurePreprocessingVersion": FEATURE_PREPROCESSING_VERSION,
        "featureNames": FEATURE_NAMES,
        "featureImportances": {
            name: round(float(imp), 6) for name, imp in zip(FEATURE_NAMES, importances)
        },
        "normalizedWeights": {
            name: round(float(weight), 6)
            for name, weight in zip(FEATURE_NAMES, normalized)
        },
        "linearWeights": {
            "normalizedRsi": round(float(normalized[0] * 2.0), 4),
            "normalizedMacd": round(float(normalized[1] * 2.0), 4),
            "normalizedVol": round(float(-normalized[2] * 1.0), 4),
            "trendBias": round(float(normalized[3] * 2.0), 4),
        },
        "bias": 0.0,
        "metadata": {
            "deploymentModelFamily": "LINEAR_SIGMOID_DERIVED_FROM_XGBOOST_IMPORTANCE",
            "sourceModelMetrics": metrics,
            "dataset": dataset_metadata,
            "generatedAt": datetime.now(timezone.utc).isoformat(),
        },
    }

    output_path.parent.mkdir(parents=True, exist_ok=True)
    output_path.write_text(
        json.dumps(weights_data, indent=2, ensure_ascii=False), encoding="utf-8"
    )
    print(f"\n权重 JSON 已导出: {output_path}")
    return weights_data


def deployed_model_metrics(
    weights_data: dict, X_train, y_train, X_test, y_test
) -> dict:
    """评估真正写入 ONNX 的线性 Sigmoid 模型，而不是来源 XGBoost 模型。"""
    weights = np.asarray(
        [weights_data["linearWeights"][name] for name in FEATURE_NAMES],
        dtype=np.float32,
    )
    bias = float(weights_data["bias"])
    scores = sigmoid(np.matmul(X_test.astype(np.float32), weights) + bias)
    predictions = (scores >= 0.5).astype(int)
    accuracy = accuracy_score(y_test, predictions)
    report = classification_report(
        y_test,
        predictions,
        target_names=["DOWN", "UP"],
        output_dict=True,
        zero_division=0,
    )
    print("\n=== 部署 ONNX 线性模型评估 ===")
    print(f"  准确率: {accuracy:.4f}")
    print(
        classification_report(
            y_test, predictions, target_names=["DOWN", "UP"], zero_division=0
        )
    )
    return {
        "algorithm": "LINEAR_SIGMOID_DERIVED_FROM_XGBOOST_IMPORTANCE",
        "trainSamples": int(len(X_train)),
        "testSamples": int(len(X_test)),
        "accuracy": round(float(accuracy), 4),
        "downPrecision": round(float(report["DOWN"]["precision"]), 4),
        "upPrecision": round(float(report["UP"]["precision"]), 4),
        "downRecall": round(float(report["DOWN"]["recall"]), 4),
        "upRecall": round(float(report["UP"]["recall"]), 4),
    }


def build_onnx_model(weights_data: dict) -> onnx.ModelProto:
    lw = weights_data["linearWeights"]
    w_vals = [lw[name] for name in FEATURE_NAMES]
    b_val = weights_data["bias"]

    input_tensor = helper.make_tensor_value_info("features", TensorProto.FLOAT, [1, 4])
    output_tensor = helper.make_tensor_value_info("score", TensorProto.FLOAT, [1, 1])
    weights = helper.make_tensor(
        "linear_weight", TensorProto.FLOAT, dims=[4, 1], vals=w_vals
    )
    bias = helper.make_tensor("linear_bias", TensorProto.FLOAT, dims=[1], vals=[b_val])

    graph = helper.make_graph(
        [
            helper.make_node(
                "MatMul", ["features", "linear_weight"], ["linear_output"]
            ),
            helper.make_node("Add", ["linear_output", "linear_bias"], ["logit"]),
            helper.make_node("Sigmoid", ["logit"], ["score"]),
        ],
        "signal_model_v2",
        [input_tensor],
        [output_tensor],
        [weights, bias],
    )
    model = helper.make_model(
        graph,
        producer_name="crypto-ml-pipeline",
        opset_imports=[helper.make_opsetid("", 17)],
    )
    model.ir_version = 9
    helper.set_model_props(
        model,
        {
            "featurePreprocessingVersion": str(
                weights_data["featurePreprocessingVersion"]
            ),
            "featureNames": json.dumps(
                weights_data["featureNames"], separators=(",", ":")
            ),
            "modelVersion": str(weights_data["version"]),
        },
    )
    onnx.checker.check_model(model)
    return model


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
    weights_path: pathlib.Path,
    onnx_path: pathlib.Path,
    metrics: dict,
    source_model_metrics: dict,
) -> dict:
    manifest = {
        "role": args.role,
        "modelName": args.model_name,
        "modelVersion": args.model_version,
        "featureVersion": dataset_metadata.get("featureVersion", "unknown"),
        "featurePreprocessingVersion": dataset_metadata.get(
            "featurePreprocessingVersion",
            FEATURE_PREPROCESSING_VERSION,
        ),
        "trainingWindow": dataset_metadata.get("trainingWindow", ""),
        "trainingDataset": dataset_metadata.get("trainingDataset", ""),
        "status": "BOOTSTRAP"
        if dataset_metadata.get("source") == "synthetic"
        else "TRAINED",
        "registeredBy": args.registered_by,
        "artifacts": {
            "onnx": str(onnx_path),
            "onnxSha256": sha256_file(onnx_path),
            "weights": str(weights_path),
            "weightsSha256": sha256_file(weights_path),
        },
        "metrics": metrics,
        "sourceModelMetrics": source_model_metrics,
        "dataset": dataset_metadata,
        "generatedAt": datetime.now(timezone.utc).isoformat(),
    }
    output_path.write_text(
        json.dumps(manifest, indent=2, ensure_ascii=False), encoding="utf-8"
    )
    print(f"Registry manifest 已导出: {output_path}")
    return manifest


def verify_onnx(onnx_path: pathlib.Path, features: np.ndarray) -> None:
    import onnxruntime as ort

    sess = ort.InferenceSession(str(onnx_path))
    test_input = features[:5].astype(np.float32)
    scores = [
        float(sess.run(["score"], {"features": feature.reshape(1, 4)})[0][0][0])
        for feature in test_input
    ]
    print("\n=== ONNX 推断验证（前 5 条） ===")
    for i, (feat, score) in enumerate(zip(test_input, scores)):
        print(f"  [{i}] features={feat.tolist()} -> score={score:.4f}")


def parse_args() -> argparse.Namespace:
    repo_root = pathlib.Path(__file__).resolve().parents[2]
    default_output = (
        repo_root / "crypto-api-service" / "src" / "main" / "resources" / "models"
    )

    parser = argparse.ArgumentParser(
        description="Train signal model and export ONNX/registry artifacts."
    )
    parser.add_argument(
        "--source", choices=["auto", "clickhouse", "synthetic"], default="clickhouse"
    )
    parser.add_argument(
        "--clickhouse-url",
        default=os.getenv("CLICKHOUSE_HTTP_URL", "http://localhost:8123"),
    )
    parser.add_argument(
        "--database", default=os.getenv("CLICKHOUSE_DATABASE", "crypto_data")
    )
    parser.add_argument("--clickhouse-user", default=os.getenv("CLICKHOUSE_USER"))
    parser.add_argument(
        "--clickhouse-password", default=os.getenv("CLICKHOUSE_PASSWORD")
    )
    parser.add_argument("--clickhouse-timeout", type=int, default=30)
    parser.add_argument(
        "--symbols", default=os.getenv("MODEL_TRAIN_SYMBOLS", ",".join(DEFAULT_SYMBOLS))
    )
    parser.add_argument("--timeframe", default=os.getenv("MODEL_TRAIN_TIMEFRAME", "1m"))
    parser.add_argument(
        "--lookback-days",
        type=int,
        default=int(os.getenv("MODEL_TRAIN_LOOKBACK_DAYS", "30")),
    )
    parser.add_argument(
        "--horizon-minutes",
        type=int,
        default=int(os.getenv("MODEL_TRAIN_HORIZON_MINUTES", "15")),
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
    parser.add_argument(
        "--limit", type=int, default=int(os.getenv("MODEL_TRAIN_LIMIT", "50000"))
    )
    parser.add_argument(
        "--min-samples",
        type=int,
        default=int(os.getenv("MODEL_TRAIN_MIN_SAMPLES", "1000")),
    )
    parser.add_argument(
        "--samples", type=int, default=10000, help="Synthetic sample count."
    )
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument(
        "--fallback-synthetic", action=argparse.BooleanOptionalAction, default=False
    )
    parser.add_argument("--output-dir", type=pathlib.Path, default=default_output)
    parser.add_argument("--model-name", default=os.getenv("MODEL_TRAIN_NAME", "dl-v1"))
    parser.add_argument("--role", default=os.getenv("MODEL_TRAIN_ROLE", "canary"))
    parser.add_argument(
        "--model-version", default=os.getenv("MODEL_TRAIN_VERSION", "dl-v1.onnx-v1")
    )
    parser.add_argument(
        "--registered-by",
        default=os.getenv("MODEL_TRAIN_REGISTERED_BY", "training-script"),
    )
    return parser.parse_args()


def main() -> None:
    args = parse_args()
    dataset = resolve_training_dataset(args)
    X_train, X_test, y_train, y_test = split_dataset(dataset, args.seed)

    print("=== 训练数据 ===")
    print(f"  来源: {dataset.metadata['source']}")
    print(f"  样本数: {len(dataset.labels)}")
    print(
        f"  标签分布: UP={int(dataset.labels.sum())}, DOWN={int(len(dataset.labels) - dataset.labels.sum())}"
    )
    print(f"  训练窗口: {dataset.metadata.get('trainingWindow')}")

    model = train_xgboost(X_train, y_train, X_test, y_test, args.seed)
    source_model_metrics = model_metrics(model, X_train, y_train, X_test, y_test)

    output_dir = args.output_dir
    weights_path = output_dir / "baseline_weights.json"
    onnx_path = output_dir / "signal_model.onnx"
    manifest_path = output_dir / "model_registry_manifest.json"

    weights_data = export_weights_json(
        model,
        weights_path,
        args.model_version,
        source_model_metrics,
        dataset.metadata,
    )
    metrics = deployed_model_metrics(weights_data, X_train, y_train, X_test, y_test)
    weights_data["metadata"]["deployedModelMetrics"] = metrics
    weights_path.write_text(
        json.dumps(weights_data, indent=2, ensure_ascii=False),
        encoding="utf-8",
    )
    onnx_model = build_onnx_model(weights_data)
    output_dir.mkdir(parents=True, exist_ok=True)
    onnx.save(onnx_model, str(onnx_path))
    print(f"ONNX 模型已导出: {onnx_path}")
    print(f"  权重: {weights_data['linearWeights']}")

    verify_onnx(onnx_path, dataset.features)
    write_registry_manifest(
        manifest_path,
        args,
        dataset.metadata,
        weights_path,
        onnx_path,
        metrics,
        source_model_metrics,
    )

    print(f"\n训练完成。产物目录: {output_dir}")


if __name__ == "__main__":
    main()
