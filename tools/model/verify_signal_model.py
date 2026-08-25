"""
Signal model 产物校验脚本（部署前 / CI gate）。

校验三件套是否相互一致:
  - signal_model.onnx
  - baseline_weights.json
  - model_registry_manifest.json

校验项:
  1. 三个文件都存在
  2. baseline_weights.json 中的 featurePreprocessingVersion 与代码 SCHEMA_VERSION 一致
  3. baseline_weights.json 中的 linearWeights 字段完整（4 个特征都在）
  4. model_registry_manifest.json 中的 SHA-256 与文件实际 hash 匹配
  5. ONNX 模型结构正常（onnx.checker.check_model 通过）
  6. ONNX 输入/输出 shape 与预期一致（[1,4] -> [1,1]）
  7. 合成制品必须标记为 BOOTSTRAP 且不可晋级
  8. 非合成训练的 accuracy 必须来自实际部署模型

退出码:
  0 — 全部通过
  1 — 任意一项失败

CI 用法:
  python tools/model/verify_signal_model.py
  python tools/model/verify_signal_model.py --models-dir <custom-dir>
"""

from __future__ import annotations

import argparse
import hashlib
import json
import pathlib
import sys


# 必须与 SignalFeaturePreprocessor.SCHEMA_VERSION (Java) 严格一致
EXPECTED_SCHEMA_VERSION = "signal-feature-preprocess-v2"
EXPECTED_FEATURE_NAMES = [
    "normalizedRsi",
    "normalizedMacd",
    "normalizedVol",
    "trendBias",
]


def sha256_file(path: pathlib.Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def check_files_exist(models_dir: pathlib.Path, strict: bool) -> tuple[bool, list[str]]:
    failures: list[str] = []
    warnings: list[str] = []
    required = ("signal_model.onnx", "baseline_weights.json")
    for name in required:
        path = models_dir / name
        if not path.exists():
            failures.append(f"missing artifact: {path}")
    manifest_path = models_dir / "model_registry_manifest.json"
    if strict and not manifest_path.exists():
        failures.append(f"missing manifest in strict mode: {manifest_path}")
    return (not failures), failures + warnings


def check_weights(models_dir: pathlib.Path) -> tuple[bool, list[str]]:
    failures: list[str] = []
    weights_path = models_dir / "baseline_weights.json"
    try:
        weights = json.loads(weights_path.read_text(encoding="utf-8"))
    except Exception as exc:
        return False, [f"baseline_weights.json parse error: {exc}"]

    schema_version = weights.get("featurePreprocessingVersion")
    if schema_version != EXPECTED_SCHEMA_VERSION:
        failures.append(
            f"featurePreprocessingVersion mismatch: expected={EXPECTED_SCHEMA_VERSION}, actual={schema_version}"
        )

    linear_weights = weights.get("linearWeights") or {}
    for name in EXPECTED_FEATURE_NAMES:
        if name not in linear_weights:
            failures.append(f"linearWeights missing feature: {name}")
        elif not isinstance(linear_weights[name], (int, float)):
            failures.append(
                f"linearWeights[{name}] not numeric: {linear_weights[name]!r}"
            )

    feature_names = weights.get("featureNames")
    if feature_names != EXPECTED_FEATURE_NAMES:
        failures.append(
            f"featureNames mismatch: expected={EXPECTED_FEATURE_NAMES}, actual={feature_names}"
        )

    return (not failures), failures


def check_manifest_consistency(
    models_dir: pathlib.Path, strict: bool
) -> tuple[bool, list[str]]:
    failures: list[str] = []
    manifest_path = models_dir / "model_registry_manifest.json"
    if not manifest_path.exists():
        # 在非 strict 模式下，缺失 manifest 是允许的（与 bootstrap 模型共存），
        # 但必须显示为 skip/warn，不能显示成已校验通过。
        if strict:
            return False, [f"missing manifest in strict mode: {manifest_path}"]
        return True, [f"not present; consistency check skipped: {manifest_path}"]
    try:
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    except Exception as exc:
        return False, [f"model_registry_manifest.json parse error: {exc}"]

    schema_version = manifest.get("featurePreprocessingVersion")
    if schema_version != EXPECTED_SCHEMA_VERSION:
        failures.append(
            f"manifest featurePreprocessingVersion mismatch: expected={EXPECTED_SCHEMA_VERSION}, actual={schema_version}"
        )

    dataset = manifest.get("dataset") or {}
    metrics = manifest.get("metrics") or {}
    synthetic = str(dataset.get("source", "")).lower() in {"synthetic", "bootstrap"}
    if synthetic:
        if manifest.get("status") != "BOOTSTRAP":
            failures.append("synthetic artifact status must be BOOTSTRAP")
        if dataset.get("promotionEligible") is not False:
            failures.append(
                "synthetic artifact must set dataset.promotionEligible=false"
            )
    else:
        algorithm = str(metrics.get("algorithm", ""))
        if algorithm != "LOGISTIC_REGRESSION_ONNX":
            failures.append(
                "non-synthetic metrics must describe the deployed ONNX model algorithm"
            )
        validation = manifest.get("validation") or dataset.get("validation") or {}
        if validation.get("method") != "CHRONOLOGICAL_PURGED_HOLDOUT":
            failures.append(
                "non-synthetic artifacts require chronological purged holdout validation"
            )

    artifacts = manifest.get("artifacts") or {}
    for kind in ("onnx", "weights"):
        artifact_path_str = artifacts.get(kind)
        artifact_sha = artifacts.get(f"{kind}Sha256")
        if not artifact_path_str:
            failures.append(f"manifest artifacts.{kind} missing")
            continue
        if not artifact_sha:
            failures.append(f"manifest artifacts.{kind}Sha256 missing")
            continue
        # manifest 中保存的是绝对路径或相对路径；优先按 manifest 字面值校验，
        # 但更可信的做法是按 models_dir 下同名文件重新计算 hash 并比对。
        target_path = models_dir / pathlib.Path(artifact_path_str).name
        if not target_path.exists():
            failures.append(
                f"manifest artifacts.{kind} points to non-existent file: {target_path}"
            )
            continue
        actual_sha = sha256_file(target_path)
        if actual_sha != artifact_sha:
            failures.append(
                f"sha256 mismatch for {kind}: manifest={artifact_sha[:12]}…, actual={actual_sha[:12]}…"
            )

    return (not failures), failures


def check_onnx_structure(models_dir: pathlib.Path) -> tuple[bool, list[str]]:
    failures: list[str] = []
    onnx_path = models_dir / "signal_model.onnx"
    try:
        import onnx as onnx_lib
    except ImportError:
        return True, ["[skip] onnx package not installed; structural check skipped"]

    try:
        model = onnx_lib.load(str(onnx_path))
        onnx_lib.checker.check_model(model)
    except Exception as exc:
        failures.append(f"onnx.checker.check_model failed: {exc}")
        return False, failures

    inputs = list(model.graph.input)
    outputs = list(model.graph.output)
    if len(inputs) != 1 or inputs[0].name != "features":
        failures.append(
            f"expected single input named 'features', got {[i.name for i in inputs]}"
        )
    if len(outputs) != 1 or outputs[0].name != "score":
        failures.append(
            f"expected single output named 'score', got {[o.name for o in outputs]}"
        )

    if inputs:
        shape = inputs[0].type.tensor_type.shape.dim
        if len(shape) != 2 or shape[1].dim_value != 4:
            failures.append(
                f"input shape mismatch: expected [batch,4], got {[d.dim_value for d in shape]}"
            )
    if outputs:
        shape = outputs[0].type.tensor_type.shape.dim
        if len(shape) != 2 or shape[1].dim_value != 1:
            failures.append(
                f"output shape mismatch: expected [batch,1], got {[d.dim_value for d in shape]}"
            )

    metadata = {entry.key: entry.value for entry in model.metadata_props}
    actual_preprocessing = metadata.get("featurePreprocessingVersion", "")
    if actual_preprocessing != EXPECTED_SCHEMA_VERSION:
        failures.append(
            "ONNX featurePreprocessingVersion mismatch: "
            f"expected={EXPECTED_SCHEMA_VERSION}, actual={actual_preprocessing or '<missing>'}"
        )

    raw_feature_names = metadata.get("featureNames", "")
    try:
        actual_feature_names = json.loads(raw_feature_names)
    except (json.JSONDecodeError, TypeError):
        actual_feature_names = [part for part in raw_feature_names.split(",") if part]
    if actual_feature_names != EXPECTED_FEATURE_NAMES:
        failures.append(
            f"ONNX featureNames mismatch: expected={EXPECTED_FEATURE_NAMES}, "
            f"actual={actual_feature_names or '<missing>'}"
        )

    model_version = metadata.get("modelVersion", "")
    if not model_version:
        failures.append("ONNX modelVersion metadata missing")

    return (not failures), failures


def main():
    repo_root = pathlib.Path(__file__).resolve().parents[2]
    default_models_dir = (
        repo_root / "crypto-api-service" / "src" / "main" / "resources" / "models"
    )
    parser = argparse.ArgumentParser(
        description="Verify signal model artifacts consistency."
    )
    parser.add_argument("--models-dir", type=pathlib.Path, default=default_models_dir)
    parser.add_argument(
        "--strict",
        action="store_true",
        help="Require model_registry_manifest.json to be present (production gate).",
    )
    args = parser.parse_args()

    print(
        f"Verifying model artifacts in {args.models_dir}"
        + (" (strict)" if args.strict else "")
    )

    all_failures: list[str] = []
    all_warnings: list[str] = []

    for name, fn in [
        ("files exist", lambda d: check_files_exist(d, args.strict)),
        ("baseline_weights.json", check_weights),
        (
            "model_registry_manifest.json",
            lambda d: check_manifest_consistency(d, args.strict),
        ),
        ("ONNX structure", check_onnx_structure),
    ]:
        ok, messages = fn(args.models_dir)
        if ok and messages:
            # check_onnx_structure 返回 ok=True + skip 警告
            for msg in messages:
                print(f"  [warn] {name}: {msg}")
                all_warnings.append(msg)
        elif ok:
            print(f"  [pass] {name}")
        else:
            for msg in messages:
                print(f"  [fail] {name}: {msg}")
                all_failures.append(f"{name}: {msg}")

    if all_failures:
        print(f"\nFAIL — {len(all_failures)} issue(s) found")
        sys.exit(1)

    print(
        "\nPASS — all artifacts consistent"
        + (f" ({len(all_warnings)} warning(s))" if all_warnings else "")
    )


if __name__ == "__main__":
    main()
