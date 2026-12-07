"""可审计的 Python 线性模型推断。

在线路径只读取经过 SHA-256 身份校验的 JSON 工件，不反序列化 pickle/joblib，
也不在请求线程启动训练进程。没有明确工件身份或输入窗口不合格时逐项返回失败。
"""

from __future__ import annotations

import hashlib
import json
import math
import os
import re
from datetime import UTC, datetime
from decimal import ROUND_HALF_UP, Decimal
from pathlib import Path
from typing import Any, TypedDict

from pydantic import BaseModel, ConfigDict, Field, field_validator
from pydantic.alias_generators import to_camel

from crypto_cognition_sidecar.api.contracts import normalize_utc

FEATURE_SPEC = (
    "rsi14|macdRatio=(ema12-ema26)/close|realizedVolatility20=log-return-stddev-ddof0|"
    "trendBias|window=120|closed=exclusive-period-end|timezone=UTC"
    "|candles=decimal8-half-up|features=rsi4,macd6,vol8,ratio10,volatility10"
    "|identity=technical-feature-identity-v2"
)
FEATURE_SPEC_DIGEST = hashlib.sha256(FEATURE_SPEC.encode("utf-8")).hexdigest()
FEATURE_NAMES = (
    "normalizedRsi",
    "normalizedMacdRatio",
    "normalizedRealizedVolatility",
    "trendBias",
)
MODEL_ENGINE = "python_linear"


class ModelSchema(BaseModel):
    model_config = ConfigDict(
        alias_generator=to_camel,
        populate_by_name=True,
        extra="forbid",
    )


class PredictionSample(ModelSchema):
    snapshot_id: str = Field(min_length=1, max_length=128)
    snapshot_digest: str = Field(min_length=1, max_length=128)
    symbol: str = Field(min_length=1, max_length=32)
    timeframe: str = Field(default="1m", min_length=2, max_length=8)
    window_start: datetime
    window_end: datetime
    available_at: datetime
    # 当前正式工件只定义最近 120 根连续已收盘 1m K 线；其他窗口必须另行建立契约。
    lookback_bars: int = Field(default=120, ge=120, le=120)
    quality_status: str = Field(min_length=1, max_length=32)
    rsi14: float = Field(ge=0.0, le=100.0)
    macd_ratio: float
    realized_volatility20: float = Field(ge=0.0)
    trend_bias: float = Field(ge=-0.5, le=0.5)

    @field_validator("window_start", "window_end", "available_at")
    @classmethod
    def normalize_time(cls, value: datetime) -> datetime:
        return normalize_utc(value)

    @field_validator("rsi14", "macd_ratio", "realized_volatility20", "trend_bias")
    @classmethod
    def finite_values(cls, value: float) -> float:
        if not math.isfinite(value):
            raise ValueError("feature_must_be_finite")
        return value


class PredictionBatchRequest(ModelSchema):
    request_id: str = Field(min_length=1, max_length=128)
    artifact_digest: str = Field(min_length=64, max_length=64, pattern=r"^[0-9a-fA-F]{64}$")
    feature_spec_digest: str = Field(min_length=64, max_length=64, pattern=r"^[0-9a-fA-F]{64}$")
    samples: list[PredictionSample] = Field(min_length=1, max_length=64)


class PredictionResult(ModelSchema):
    snapshot_id: str
    snapshot_digest: str
    requested_artifact_digest: str
    status: str
    actual_artifact_digest: str | None = None
    model_family: str | None = None
    engine: str | None = None
    feature_spec_digest: str | None = None
    score_raw: str | None = None
    decision_score: str | None = None
    score_semantics: str = "uncalibrated_direction_score"
    generated_at: datetime
    error_code: str | None = None
    retryable: bool = False


class PredictionBatchResponse(ModelSchema):
    request_id: str
    results: list[PredictionResult]


class ShadowComparisonRequest(ModelSchema):
    """同一特征快照上的只读候选比较请求。

    候选模型的加载和计算必须留在 Python；Java 只提供已经过业务校验的快照，
    不把本地文件路径或未经授权的向量交给 sidecar。
    """

    request_id: str = Field(min_length=1, max_length=128)
    artifact_digest: str = Field(min_length=64, max_length=64, pattern=r"^[0-9a-fA-F]{64}$")
    feature_spec_digest: str = Field(min_length=64, max_length=64, pattern=r"^[0-9a-fA-F]{64}$")
    baseline_model_name: str = Field(min_length=1, max_length=128)
    baseline_model_version: str = Field(min_length=1, max_length=128)
    samples: list[PredictionSample] = Field(min_length=1, max_length=5000)


class ShadowComparisonResponse(ModelSchema):
    request_id: str
    status: str
    coverage_count: int = 0
    difference_rate: float = 0.0
    failure_rate: float = 0.0
    source_snapshot_count: int = 0
    failed_snapshot_count: int = 0
    baseline_model_name: str
    baseline_model_version: str
    candidate_artifact_digest: str
    feature_spec_digest: str
    error_code: str | None = None


class ArtifactError(RuntimeError):
    pass


def _require_deployable_artifact(artifact: dict[str, Any]) -> None:
    """拒绝初始化/合成工件进入正式预测路径。"""
    metadata = artifact.get("metadata")
    if not isinstance(metadata, dict):
        raise ArtifactError("model_metadata_missing")
    source = str(metadata.get("source") or "").strip().lower()
    if source in {"", "bootstrap", "synthetic", "unknown"}:
        raise ArtifactError("model_artifact_not_deployable")
    if metadata.get("promotionEligible") is not True:
        raise ArtifactError("model_artifact_not_deployable")


class LinearArtifactStore:
    """加载内容寻址线性工件并验证其结构。

    ``COGNITION_MODEL_ARTIFACT_PATH`` 适用于单工件开发环境；生产环境应配置
    ``COGNITION_MODEL_ARTIFACT_DIR``，并以请求中的 SHA-256 为文件名（``<digest>.json``）。
    请求本身不能传任意路径，避免模型调用把 sidecar 当成本地文件读取器。
    """

    def __init__(
        self,
        path: str | Path | None = None,
        directory: str | Path | None = None,
    ) -> None:
        configured_path = path or os.getenv("COGNITION_MODEL_ARTIFACT_PATH", "")
        configured_directory = directory or os.getenv("COGNITION_MODEL_ARTIFACT_DIR", "")
        self.path = Path(configured_path).expanduser() if configured_path else None
        self.directory = Path(configured_directory).expanduser() if configured_directory else None

    def candidate_paths(self) -> tuple[Path, ...]:
        """返回可供能力探针校验的候选工件路径。"""
        if self.path is not None:
            return (self.path,)
        if self.directory is None or not self.directory.is_dir():
            return ()
        return tuple(
            path
            for path in sorted(self.directory.glob("*.json"))
            if re.fullmatch(r"[0-9a-fA-F]{64}", path.stem)
        )

    def load(self, expected_digest: str) -> tuple[dict[str, Any], str]:
        path = self.path
        if path is None and self.directory is not None:
            path = self.directory / f"{expected_digest.lower()}.json"
        if path is None or not path.is_file():
            raise ArtifactError("model_artifact_unavailable")
        raw = path.read_bytes()
        digest = hashlib.sha256(raw).hexdigest()
        if digest.lower() != expected_digest.lower():
            raise ArtifactError("model_artifact_digest_mismatch")
        if len(raw) > 1_048_576:
            raise ArtifactError("model_artifact_too_large")
        try:
            artifact = json.loads(raw.decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError) as exc:
            raise ArtifactError("model_artifact_invalid_json") from exc
        if not isinstance(artifact, dict):
            raise ArtifactError("model_artifact_invalid_shape")
        if artifact.get("featureSpecDigest") != FEATURE_SPEC_DIGEST:
            raise ArtifactError("model_feature_spec_mismatch")
        if artifact.get("featureNames") != list(FEATURE_NAMES):
            raise ArtifactError("model_feature_order_mismatch")
        weights = artifact.get("linearWeights")
        if not isinstance(weights, dict) or any(
            not isinstance(weights.get(name), (int, float))
            or not math.isfinite(float(weights[name]))
            for name in FEATURE_NAMES
        ):
            raise ArtifactError("model_weights_invalid")
        model_family = artifact.get("modelFamily")
        if model_family != "logistic_regression":
            raise ArtifactError("model_family_unsupported")
        if artifact.get("positiveLabel") != "UP" or artifact.get("negativeLabel") != "DOWN":
            raise ArtifactError("model_label_contract_mismatch")
        version = artifact.get("version")
        if not isinstance(version, str) or not version.strip():
            raise ArtifactError("model_version_missing")
        bias = artifact.get("bias")
        if not isinstance(bias, (int, float)) or not math.isfinite(float(bias)):
            raise ArtifactError("model_bias_invalid")
        _require_deployable_artifact(artifact)
        return artifact, digest


def inspect_configured_artifact(
    store: LinearArtifactStore | None = None,
) -> tuple[bool, str | None, str | None]:
    """校验配置的模型工件，供健康检查复用正式加载路径。"""
    artifact_store = store or LinearArtifactStore()
    candidates = artifact_store.candidate_paths()
    if not candidates:
        return False, "model_artifact_not_configured", None

    errors: list[str] = []
    for path in candidates:
        try:
            digest = hashlib.sha256(path.read_bytes()).hexdigest()
            _, actual_digest = artifact_store.load(digest)
            return True, None, actual_digest
        except (ArtifactError, OSError) as exc:
            errors.append(str(exc) or type(exc).__name__)

    return False, errors[0] if errors else "model_artifact_unavailable", None


def _sigmoid(value: float) -> float:
    if value >= 0:
        z = math.exp(-value)
        return 1.0 / (1.0 + z)
    z = math.exp(value)
    return z / (1.0 + z)


def _normalized_features(sample: PredictionSample) -> tuple[float, ...]:
    rsi = _sigmoid((sample.rsi14 - 50.0) / 20.0)
    macd = math.tanh(sample.macd_ratio / 0.005)
    volatility = 1.0 - 1.0 / (1.0 + sample.realized_volatility20 / 0.02)
    return rsi, macd, volatility, sample.trend_bias


def _invalid_result(
    sample: PredictionSample, request: PredictionBatchRequest, code: str
) -> PredictionResult:
    return PredictionResult(
        snapshot_id=sample.snapshot_id,
        snapshot_digest=sample.snapshot_digest,
        requested_artifact_digest=request.artifact_digest,
        status="INVALID_INPUT",
        generated_at=datetime.now(UTC),
        error_code=code,
    )


def predict_batch(
    request: PredictionBatchRequest,
    store: LinearArtifactStore | None = None,
) -> PredictionBatchResponse:
    generated_at = datetime.now(UTC)
    if request.feature_spec_digest != FEATURE_SPEC_DIGEST:
        return PredictionBatchResponse(
            request_id=request.request_id,
            results=[
                _invalid_result(sample, request, "feature_spec_mismatch")
                for sample in request.samples
            ],
        )
    try:
        artifact, digest = (store or LinearArtifactStore()).load(request.artifact_digest)
    except ArtifactError as exc:
        return PredictionBatchResponse(
            request_id=request.request_id,
            results=[
                PredictionResult(
                    snapshot_id=sample.snapshot_id,
                    snapshot_digest=sample.snapshot_digest,
                    requested_artifact_digest=request.artifact_digest,
                    status="MODEL_UNAVAILABLE",
                    generated_at=generated_at,
                    error_code=str(exc),
                    retryable=str(exc) in {"model_artifact_unavailable"},
                )
                for sample in request.samples
            ],
        )
    weights = artifact["linearWeights"]
    bias = float(artifact["bias"])
    model_family = str(artifact.get("modelFamily") or "logistic_regression")
    results: list[PredictionResult] = []
    for sample in request.samples:
        if (
            sample.timeframe != "1m"
            or sample.quality_status.upper() not in {"VALID", "OK"}
            or sample.window_end <= sample.window_start
            or sample.available_at < sample.window_end
            or sample.trend_bias < -0.5
            or sample.trend_bias > 0.5
        ):
            results.append(_invalid_result(sample, request, "snapshot_contract_invalid"))
            continue
        values = _normalized_features(sample)
        score = _sigmoid(
            bias
            + sum(
                float(weights[name]) * value
                for name, value in zip(FEATURE_NAMES, values, strict=True)
            )
        )
        score_text = format(score, ".17g")
        decision_score = format(
            Decimal(str(score)).quantize(Decimal("0.000001"), rounding=ROUND_HALF_UP),
            ".6f",
        )
        results.append(
            PredictionResult(
                snapshot_id=sample.snapshot_id,
                snapshot_digest=sample.snapshot_digest,
                requested_artifact_digest=request.artifact_digest,
                status="OK",
                actual_artifact_digest=digest,
                model_family=model_family,
                engine=MODEL_ENGINE,
                feature_spec_digest=FEATURE_SPEC_DIGEST,
                score_raw=score_text,
                decision_score=decision_score,
                generated_at=generated_at,
            )
        )
    return PredictionBatchResponse(request_id=request.request_id, results=results)


class _ShadowComparisonFields(TypedDict):
    request_id: str
    baseline_model_name: str
    baseline_model_version: str
    candidate_artifact_digest: str
    feature_spec_digest: str


def compare_shadow(
    request: ShadowComparisonRequest,
    store: LinearArtifactStore | None = None,
) -> ShadowComparisonResponse:
    """在 sidecar 内完成候选评分与确定性基线的只读比较。"""

    base = _ShadowComparisonFields(
        request_id=request.request_id,
        baseline_model_name=request.baseline_model_name,
        baseline_model_version=request.baseline_model_version,
        candidate_artifact_digest=request.artifact_digest,
        feature_spec_digest=request.feature_spec_digest,
    )
    if request.feature_spec_digest != FEATURE_SPEC_DIGEST:
        return ShadowComparisonResponse(
            **base,
            status="INVALID_REQUEST",
            error_code="feature_spec_mismatch",
        )
    try:
        artifact, digest = (store or LinearArtifactStore()).load(request.artifact_digest)
    except ArtifactError as exc:
        return ShadowComparisonResponse(
            **base,
            status="MODEL_UNAVAILABLE",
            error_code=str(exc),
        )

    weights = artifact["linearWeights"]
    bias = float(artifact["bias"])
    valid = 0
    failed = 0
    different = 0
    for sample in request.samples:
        if (
            sample.timeframe != "1m"
            or sample.quality_status.upper() not in {"VALID", "OK"}
            or sample.window_end <= sample.window_start
            or sample.available_at < sample.window_end
            or sample.trend_bias < -0.5
            or sample.trend_bias > 0.5
        ):
            failed += 1
            continue
        features = _normalized_features(sample)
        candidate = _sigmoid(
            bias
            + sum(
                float(weights[name]) * value
                for name, value in zip(FEATURE_NAMES, features, strict=True)
            )
        )
        baseline = max(
            0.0,
            min(
                1.0,
                0.5
                + 0.10 * (features[0] - 0.5)
                + 0.20 * features[1]
                + 0.25 * features[3]
                - 0.05 * features[2],
            ),
        )
        if not math.isfinite(candidate) or not 0.0 <= candidate <= 1.0:
            failed += 1
            continue
        valid += 1
        if (baseline >= 0.5) != (candidate >= 0.5):
            different += 1
    total = valid + failed
    if valid == 0:
        return ShadowComparisonResponse(
            **base,
            status="NO_VALID_SAMPLES",
            source_snapshot_count=total,
            failed_snapshot_count=failed,
            failure_rate=1.0 if total else 0.0,
            error_code="all_snapshots_invalid",
        )
    base["candidate_artifact_digest"] = digest
    return ShadowComparisonResponse(
        **base,
        status="COMPLETED",
        coverage_count=valid,
        difference_rate=different / valid,
        failure_rate=failed / total if total else 0.0,
        source_snapshot_count=total,
        failed_snapshot_count=failed,
    )
