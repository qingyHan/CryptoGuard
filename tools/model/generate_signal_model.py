"""生成不可晋升的本地线性模型引导工件。

该脚本只用于开发环境的启动与契约测试。没有真实历史标签时，工件明确标记为
``promotionEligible=false``，不会被生产模型治理流程批准。
"""

from __future__ import annotations

import argparse
import hashlib
import json
from datetime import UTC, datetime
from pathlib import Path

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
WEIGHTS = {
    "normalizedRsi": 0.6,
    "normalizedMacdRatio": 0.9,
    "normalizedRealizedVolatility": -0.3,
    "trendBias": 1.0,
}


def artifact(model_version: str) -> dict:
    return {
        "version": model_version,
        "positiveLabel": "UP",
        "negativeLabel": "DOWN",
        "labelDefinition": "1=UP, 0=DOWN; neutral samples excluded",
        "featurePreprocessingVersion": FEATURE_PREPROCESSING_VERSION,
        "featureSpecDigest": FEATURE_SPEC_DIGEST,
        "featureNames": FEATURE_NAMES,
        "modelFamily": "logistic_regression",
        "linearWeights": WEIGHTS,
        "bias": 0.0,
        "metadata": {
            "source": "bootstrap",
            "trainingDataset": "bootstrap-no-historical-data",
            "trainingWindow": "bootstrap-no-historical-data",
            "sampleCount": 0,
            "promotionEligible": False,
            "generatedAt": datetime.now(UTC).isoformat(),
        },
    }


def sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main() -> None:
    parser = argparse.ArgumentParser(description="Generate a bootstrap JSON signal model.")
    parser.add_argument(
        "--output-dir",
        type=Path,
        default=Path(__file__).resolve().parents[2]
        / "crypto-api-service"
        / "src"
        / "main"
        / "resources"
        / "models",
    )
    parser.add_argument("--model-version", default="linear-bootstrap-2026-12")
    args = parser.parse_args()
    args.output_dir.mkdir(parents=True, exist_ok=True)

    payload = artifact(args.model_version)
    model_path = args.output_dir / "signal_model.json"
    manifest_path = args.output_dir / "model_registry_manifest.json"
    serialized = json.dumps(payload, indent=2, ensure_ascii=False) + "\n"
    model_path.write_text(serialized, encoding="utf-8")
    manifest = {
        "role": "canary",
        "modelName": "linear-candidate",
        "modelVersion": args.model_version,
        "modelFamily": "logistic_regression",
        "positiveLabel": "UP",
        "negativeLabel": "DOWN",
        "featureVersion": "technical-1m",
        "featureSpecDigest": FEATURE_SPEC_DIGEST,
        "featurePreprocessingVersion": FEATURE_PREPROCESSING_VERSION,
        "trainingWindow": "bootstrap-no-historical-data",
        "trainingDataset": "bootstrap-no-historical-data",
        "status": "BOOTSTRAP",
        "registeredBy": "bootstrap-script",
        "artifacts": {
            "model": model_path.name,
            "modelSha256": sha256(model_path),
        },
        "metrics": {"provenance": "BOOTSTRAP", "promotionEligible": False},
        "dataset": {
            "source": "bootstrap",
            "sampleCount": 0,
            "promotionEligible": False,
        },
        "generatedAt": datetime.now(UTC).isoformat(),
    }
    manifest_path.write_text(
        json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8"
    )
    print(f"JSON model artifacts written to {args.output_dir}")


if __name__ == "__main__":
    main()
