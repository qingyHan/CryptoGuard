"""校验线性模型 JSON 工件与注册清单的一致性。"""

from __future__ import annotations

import argparse
import hashlib
import json
import sys
from pathlib import Path

EXPECTED_SCHEMA_VERSION = "signal-feature-preprocess"
EXPECTED_FEATURE_SPEC = (
    "rsi14|macdRatio=(ema12-ema26)/close|realizedVolatility20=log-return-stddev-ddof0|"
    "trendBias|window=120|closed=exclusive-period-end|timezone=UTC"
    "|candles=decimal8-half-up|features=rsi4,macd6,vol8,ratio10,volatility10"
    "|identity=technical-feature-identity-v2"
)
EXPECTED_FEATURE_SPEC_DIGEST = hashlib.sha256(EXPECTED_FEATURE_SPEC.encode("utf-8")).hexdigest()
EXPECTED_FEATURE_NAMES = [
    "normalizedRsi",
    "normalizedMacdRatio",
    "normalizedRealizedVolatility",
    "trendBias",
]


def sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def check_model(path: Path) -> list[str]:
    errors: list[str] = []
    try:
        payload = json.loads(path.read_text(encoding="utf-8"))
    except Exception as exc:
        return [f"model JSON parse error: {exc}"]
    if payload.get("featurePreprocessingVersion") != EXPECTED_SCHEMA_VERSION:
        errors.append("feature preprocessing contract mismatch")
    if payload.get("featureSpecDigest") != EXPECTED_FEATURE_SPEC_DIGEST:
        errors.append("feature specification digest mismatch")
    if payload.get("featureNames") != EXPECTED_FEATURE_NAMES:
        errors.append("feature order mismatch")
    weights = payload.get("linearWeights") or {}
    for name in EXPECTED_FEATURE_NAMES:
        if not isinstance(weights.get(name), (int, float)):
            errors.append(f"linear weight missing or non-numeric: {name}")
    if not isinstance(payload.get("version"), str) or not payload["version"].strip():
        errors.append("model version missing")
    if payload.get("modelFamily") != "logistic_regression":
        errors.append("unsupported model family")
    if payload.get("positiveLabel") != "UP" or payload.get("negativeLabel") != "DOWN":
        errors.append("binary label contract mismatch")
    return errors


def check_manifest(models_dir: Path, strict: bool) -> list[str]:
    path = models_dir / "model_registry_manifest.json"
    if not path.exists():
        return ["manifest missing"] if strict else []
    try:
        manifest = json.loads(path.read_text(encoding="utf-8"))
    except Exception as exc:
        return [f"manifest JSON parse error: {exc}"]
    errors: list[str] = []
    if manifest.get("featurePreprocessingVersion") != EXPECTED_SCHEMA_VERSION:
        errors.append("manifest preprocessing contract mismatch")
    if manifest.get("featureSpecDigest") != EXPECTED_FEATURE_SPEC_DIGEST:
        errors.append("manifest feature specification digest mismatch")
    artifacts = manifest.get("artifacts") or {}
    for kind in ("model",):
        value = artifacts.get(kind)
        expected = artifacts.get(f"{kind}Sha256")
        if not value or not expected:
            errors.append(f"manifest artifacts.{kind} is incomplete")
            continue
        artifact_ref = Path(str(value))
        # 清单会随工件跨主机复制；禁止开发机绝对路径、Windows 反斜杠和目录穿越。
        if (
            artifact_ref.is_absolute()
            or ".." in artifact_ref.parts
            or "\\" in str(value)
            or ":" in str(value)
        ):
            errors.append(f"manifest artifact path is not portable: {value}")
            continue
        target = models_dir / artifact_ref
        if not target.exists():
            errors.append(f"manifest artifact missing: {target.name}")
        elif sha256(target).lower() != str(expected).lower():
            errors.append(f"manifest hash mismatch: {kind}")
    dataset = manifest.get("dataset") or {}
    if str(dataset.get("source", "")).lower() in {"bootstrap", "synthetic"}:
        if manifest.get("status") != "BOOTSTRAP" or dataset.get("promotionEligible") is not False:
            errors.append("bootstrap artifact must not be promotion eligible")
    return errors


def main() -> None:
    parser = argparse.ArgumentParser(description="Verify JSON signal model artifacts.")
    parser.add_argument(
        "--models-dir",
        type=Path,
        default=Path(__file__).resolve().parents[2]
        / "crypto-api-service"
        / "src"
        / "main"
        / "resources"
        / "models",
    )
    parser.add_argument("--strict", action="store_true")
    args = parser.parse_args()
    errors = check_model(args.models_dir / "signal_model.json") + check_manifest(
        args.models_dir, args.strict
    )
    if errors:
        for error in errors:
            print(f"[fail] {error}")
        sys.exit(1)
    print("PASS — JSON model artifacts are consistent")


if __name__ == "__main__":
    main()
