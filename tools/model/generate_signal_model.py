"""
Bootstrap signal model 生成脚本（无需 XGBoost / sklearn）。

适用场景:
  - 全新仓库初始化: 在没有真实训练样本时，生成一个最小可用的线性 ONNX 模型，
    让 OnnxInferenceService 能立即加载并执行推断（替代 ONNX 缺失时的规则回退）。
  - CI 烟囱测试: 用最少依赖（只需要 onnx 包）验证 ONNX 编排链路。

非适用场景:
  - 生产模型训练 — 请使用 tools/model/train_signal_model.py（基于真实 ClickHouse 样本 + XGBoost）

输出与 train_signal_model.py 保持同样的"产物三件套"契约:
  1. signal_model.onnx          — ONNX 模型文件
  2. baseline_weights.json      — 线性权重 + featurePreprocessingVersion 元数据
  3. model_registry_manifest.json — 模型注册凭证（含 SHA-256 / 训练窗口 / 数据集）

这样 BootstrapWeightProvider / OnnxInferenceService / ModelVersionRegistry 三方
都能在 bootstrap 状态下走完整的产物校验链路，避免"占位 onnx + 占位 manifest"
之间的契约偏差。

使用:
  python tools/model/generate_signal_model.py
  python tools/model/generate_signal_model.py --output-dir <custom-dir>
"""

from __future__ import annotations

import argparse
import hashlib
import json
import pathlib
from datetime import datetime, timezone

import onnx
from onnx import TensorProto, helper


# 与 SignalFeaturePreprocessor.SCHEMA_VERSION (Java) 必须严格一致 —
# 升级前先 bump SCHEMA_VERSION，再同步本常量。
FEATURE_PREPROCESSING_VERSION = "signal-feature-preprocess-v2"
FEATURE_NAMES = ["normalizedRsi", "normalizedMacd", "normalizedVol", "trendBias"]

# 启发式权重: 与 RuleBasedSignalScheduler.computeBaselineScore() 中的硬编码值一致；
# 在没有真实训练数据时这是合理的 placeholder。
BOOTSTRAP_LINEAR_WEIGHTS = {
    "normalizedRsi": 0.6,
    "normalizedMacd": 0.9,
    "normalizedVol": -0.3,
    "trendBias": 1.0,
}
BOOTSTRAP_BIAS = 0.0
BOOTSTRAP_MODEL_NAME = "stat-v1"
BOOTSTRAP_MODEL_VERSION = "stat-v1.bootstrap-v1"


def build_onnx_model(
    weights: dict[str, float],
    bias: float,
    model_version: str = BOOTSTRAP_MODEL_VERSION,
) -> onnx.ModelProto:
    """构造与 train_signal_model.build_onnx_model 输出兼容的最小 ONNX 图。"""
    w_vals = [float(weights[name]) for name in FEATURE_NAMES]

    input_tensor = helper.make_tensor_value_info("features", TensorProto.FLOAT, [1, 4])
    output_tensor = helper.make_tensor_value_info("score", TensorProto.FLOAT, [1, 1])

    weight_init = helper.make_tensor(
        "linear_weight",
        TensorProto.FLOAT,
        dims=[4, 1],
        vals=w_vals,
    )
    bias_init = helper.make_tensor(
        "linear_bias",
        TensorProto.FLOAT,
        dims=[1],
        vals=[float(bias)],
    )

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
        [weight_init, bias_init],
    )

    model = helper.make_model(
        graph,
        producer_name="crypto-bootstrap",
        opset_imports=[helper.make_opsetid("", 17)],
    )
    model.ir_version = 9

    helper.set_model_props(
        model,
        {
            "featurePreprocessingVersion": FEATURE_PREPROCESSING_VERSION,
            # ONNX metadata values只能是字符串；特征列表统一编码为 JSON，
            # 与训练脚本、Java 推理端和严格验证器使用同一份契约。
            "featureNames": json.dumps(FEATURE_NAMES, separators=(",", ":")),
            "modelVersion": model_version,
        },
    )
    onnx.checker.check_model(model)
    return model


def write_baseline_weights(
    output_path: pathlib.Path,
    model_version: str,
    weights: dict[str, float],
    bias: float,
) -> dict:
    """写出线性权重 JSON。结构兼容 train_signal_model.py 的 baseline_weights.json。"""
    weights_data = {
        "version": model_version,
        "featurePreprocessingVersion": FEATURE_PREPROCESSING_VERSION,
        "featureNames": FEATURE_NAMES,
        # bootstrap 模型没有 importance / 标准化权重信息，但保留字段供契约一致
        "featureImportances": {name: 0.25 for name in FEATURE_NAMES},
        "normalizedWeights": {name: 0.25 for name in FEATURE_NAMES},
        "linearWeights": {
            name: round(float(weights[name]), 6) for name in FEATURE_NAMES
        },
        "bias": float(bias),
        "metadata": {
            "source": "bootstrap",
            "trainingDataset": "bootstrap://generate-signal-model.py",
            "trainingWindow": "bootstrap-no-historical-data",
            "sampleCount": 0,
            "accuracy": None,
            "labelRule": "rule-of-thumb-weights",
            "generatedAt": datetime.now(timezone.utc).isoformat(),
        },
    }
    output_path.parent.mkdir(parents=True, exist_ok=True)
    output_path.write_text(
        json.dumps(weights_data, indent=2, ensure_ascii=False), encoding="utf-8"
    )
    print(f"wrote {output_path}")
    return weights_data


def sha256_file(path: pathlib.Path) -> str:
    """计算文件 SHA-256，用于 model_registry_manifest 凭证。"""
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def write_registry_manifest(
    output_path: pathlib.Path,
    weights_path: pathlib.Path,
    onnx_path: pathlib.Path,
    role: str,
    model_name: str,
    model_version: str,
) -> dict:
    """写出 model_registry_manifest.json，结构兼容 train_signal_model.py。"""
    manifest = {
        "role": role,
        "modelName": model_name,
        "modelVersion": model_version,
        "featureVersion": "technical-1m-v1",
        "featurePreprocessingVersion": FEATURE_PREPROCESSING_VERSION,
        "trainingWindow": "bootstrap-no-historical-data",
        "trainingDataset": "bootstrap://generate-signal-model.py",
        "status": "BOOTSTRAP",
        "registeredBy": "bootstrap-script",
        "artifacts": {
            "onnx": str(onnx_path),
            "onnxSha256": sha256_file(onnx_path),
            "weights": str(weights_path),
            "weightsSha256": sha256_file(weights_path),
        },
        "metrics": {
            "provenance": "BOOTSTRAP",
            "metricModel": "NOT_EVALUATED_BOOTSTRAP",
            "deploymentModelFamily": "LINEAR_SIGMOID_RULE_OF_THUMB",
            "accuracy": None,
            "trainSamples": 0,
            "testSamples": 0,
        },
        "dataset": {
            "source": "bootstrap",
            "trainingDataset": "bootstrap://generate-signal-model.py",
            "sampleCount": 0,
            "promotionEligible": False,
        },
        "generatedAt": datetime.now(timezone.utc).isoformat(),
    }
    output_path.write_text(
        json.dumps(manifest, indent=2, ensure_ascii=False), encoding="utf-8"
    )
    print(f"wrote {output_path}")
    return manifest


def parse_args() -> argparse.Namespace:
    repo_root = pathlib.Path(__file__).resolve().parents[2]
    # 默认写入 tools/model/output/ 而不是 src/main/resources/models/，避免覆盖
    # 已有的生产模型产物。如需替换 classpath 模型，使用 --output-dir 显式指定。
    default_output = repo_root / "tools" / "model" / "output"
    parser = argparse.ArgumentParser(
        description="Generate bootstrap signal model artifacts."
    )
    parser.add_argument("--output-dir", type=pathlib.Path, default=default_output)
    parser.add_argument("--model-name", default=BOOTSTRAP_MODEL_NAME)
    parser.add_argument("--model-version", default=BOOTSTRAP_MODEL_VERSION)
    parser.add_argument(
        "--role",
        default="baseline",
        choices=["baseline", "canary", "challenger"],
    )
    return parser.parse_args()


def main():
    args = parse_args()
    output_dir: pathlib.Path = args.output_dir
    output_dir.mkdir(parents=True, exist_ok=True)

    onnx_path = output_dir / "signal_model.onnx"
    weights_path = output_dir / "baseline_weights.json"
    manifest_path = output_dir / "model_registry_manifest.json"

    onnx.save(
        build_onnx_model(
            BOOTSTRAP_LINEAR_WEIGHTS,
            BOOTSTRAP_BIAS,
            args.model_version,
        ),
        onnx_path,
    )
    print(f"wrote {onnx_path}")

    write_baseline_weights(
        weights_path, args.model_version, BOOTSTRAP_LINEAR_WEIGHTS, BOOTSTRAP_BIAS
    )
    write_registry_manifest(
        manifest_path,
        weights_path,
        onnx_path,
        role=args.role,
        model_name=args.model_name,
        model_version=args.model_version,
    )
    print("\nbootstrap artifacts ready.")
    print("Next steps:")
    print("  1. Inspect baseline_weights.json + model_registry_manifest.json")
    print("  2. (Optional) Register via POST /api/analysis/model/registry/register")
    print("  3. Use tools/model/train_signal_model.py for production-quality training")


if __name__ == "__main__":
    main()
