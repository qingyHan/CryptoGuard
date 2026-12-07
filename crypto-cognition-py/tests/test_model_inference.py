from __future__ import annotations

import hashlib
import json
from datetime import UTC, datetime, timedelta
from pathlib import Path

import pytest

from crypto_cognition_sidecar.models.inference import (
    FEATURE_NAMES,
    FEATURE_SPEC_DIGEST,
    LinearArtifactStore,
    PredictionBatchRequest,
    ShadowComparisonRequest,
    compare_shadow,
    inspect_configured_artifact,
    predict_batch,
)
from crypto_cognition_sidecar.models.training import TrainingJobRequest


def test_shared_feature_contract_fixes_inference_vectors_and_specification():
    from crypto_cognition_sidecar.models.inference import PredictionSample, _normalized_features

    fixture = json.loads(
        (
            Path(__file__).resolve().parents[2] / "tests/fixtures/signal-feature-contract.json"
        ).read_text(encoding="utf-8")
    )
    assert (
        FEATURE_SPEC_DIGEST == hashlib.sha256(fixture["specification"].encode("utf-8")).hexdigest()
    )
    for row in fixture["cases"]:
        payload = _sample() | {
            "rsi14": row["rsi"],
            "macdRatio": row["macdRatio"],
            "realizedVolatility20": row["volatility"],
            "trendBias": row["expected"][3],
        }
        assert _normalized_features(PredictionSample.model_validate(payload)) == pytest.approx(
            row["expected"], rel=0, abs=1e-12
        )


def _sample() -> dict:
    end = datetime(2026, 8, 28, 12, 0, tzinfo=UTC)
    return {
        "snapshotId": "snapshot-1",
        "snapshotDigest": "snapshot-digest",
        "symbol": "BTC-USDT",
        "timeframe": "1m",
        "windowStart": (end - timedelta(minutes=120)).isoformat(),
        "windowEnd": end.isoformat(),
        "availableAt": (end + timedelta(seconds=2)).isoformat(),
        "lookbackBars": 120,
        "qualityStatus": "VALID",
        "rsi14": 50.0,
        "macdRatio": 0.0,
        "realizedVolatility20": 0.02,
        "trendBias": 0.0,
    }


def _artifact(path) -> str:
    payload = {
        "version": "test-linear",
        "featurePreprocessingVersion": "signal-feature-preprocess",
        "featureSpecDigest": FEATURE_SPEC_DIGEST,
        "featureNames": list(FEATURE_NAMES),
        "linearWeights": {name: 0.0 for name in FEATURE_NAMES},
        "bias": 0.0,
        "modelFamily": "logistic_regression",
        "positiveLabel": "UP",
        "negativeLabel": "DOWN",
        "metadata": {"source": "validated", "promotionEligible": True},
    }
    raw = (json.dumps(payload, sort_keys=True) + "\n").encode()
    path.write_bytes(raw)
    return hashlib.sha256(raw).hexdigest()


def test_prediction_batch_is_deterministic_and_identity_bound(tmp_path):
    path = tmp_path / "signal_model.json"
    digest = _artifact(path)
    request = PredictionBatchRequest(
        requestId="request-1",
        artifactDigest=digest,
        featureSpecDigest=FEATURE_SPEC_DIGEST,
        samples=[_sample()],
    )

    result = predict_batch(request, LinearArtifactStore(path))

    item = result.results[0]
    assert item.status == "OK"
    assert item.actual_artifact_digest == digest
    assert item.engine == "python_linear"
    assert item.decision_score == "0.500000"


def test_prediction_rejects_invalid_snapshot_without_dropping_row(tmp_path):
    path = tmp_path / "signal_model.json"
    digest = _artifact(path)
    sample = _sample()
    sample["qualityStatus"] = "UNKNOWN"
    request = PredictionBatchRequest(
        requestId="request-2",
        artifactDigest=digest,
        featureSpecDigest=FEATURE_SPEC_DIGEST,
        samples=[sample],
    )

    item = predict_batch(request, LinearArtifactStore(path)).results[0]
    assert item.status == "INVALID_INPUT"
    assert item.error_code == "snapshot_contract_invalid"


def test_prediction_rejects_bootstrap_artifact_as_not_deployable(tmp_path):
    path = tmp_path / "signal_model.json"
    payload = {
        "version": "bootstrap",
        "featurePreprocessingVersion": "signal-feature-preprocess",
        "featureSpecDigest": FEATURE_SPEC_DIGEST,
        "featureNames": list(FEATURE_NAMES),
        "linearWeights": {name: 0.0 for name in FEATURE_NAMES},
        "bias": 0.0,
        "modelFamily": "logistic_regression",
        "positiveLabel": "UP",
        "negativeLabel": "DOWN",
        "metadata": {"source": "bootstrap", "promotionEligible": False},
    }
    raw = (json.dumps(payload, sort_keys=True) + "\n").encode()
    path.write_bytes(raw)
    digest = hashlib.sha256(raw).hexdigest()
    request = PredictionBatchRequest(
        requestId="request-bootstrap",
        artifactDigest=digest,
        featureSpecDigest=FEATURE_SPEC_DIGEST,
        samples=[_sample()],
    )

    result = predict_batch(request, LinearArtifactStore(path))

    assert result.results[0].status == "MODEL_UNAVAILABLE"
    assert result.results[0].error_code == "model_artifact_not_deployable"


def test_artifact_capability_uses_the_same_deployability_checks(tmp_path):
    path = tmp_path / "signal_model.json"
    _artifact(path)

    available, reason, digest = inspect_configured_artifact(LinearArtifactStore(path))

    assert available is True
    assert reason is None
    assert digest is not None


def test_artifact_capability_rejects_bootstrap_artifact(tmp_path):
    path = tmp_path / "signal_model.json"
    payload = {
        "version": "bootstrap",
        "featurePreprocessingVersion": "signal-feature-preprocess",
        "featureSpecDigest": FEATURE_SPEC_DIGEST,
        "featureNames": list(FEATURE_NAMES),
        "linearWeights": {name: 0.0 for name in FEATURE_NAMES},
        "bias": 0.0,
        "modelFamily": "logistic_regression",
        "positiveLabel": "UP",
        "negativeLabel": "DOWN",
        "metadata": {"source": "bootstrap", "promotionEligible": False},
    }
    raw = (json.dumps(payload, sort_keys=True) + "\n").encode()
    path.write_bytes(raw)

    available, reason, digest = inspect_configured_artifact(LinearArtifactStore(path))

    assert available is False
    assert reason == "model_artifact_not_deployable"
    assert digest is None


def test_prediction_rejects_non_canonical_lookback_window():
    sample = _sample()
    sample["lookbackBars"] = 121
    with pytest.raises(ValueError):
        PredictionBatchRequest(
            requestId="request-lookback",
            artifactDigest="a" * 64,
            featureSpecDigest=FEATURE_SPEC_DIGEST,
            samples=[sample],
        )


def test_shadow_comparison_runs_inside_python_and_reports_invalid_rows(tmp_path):
    path = tmp_path / "signal_model.json"
    digest = _artifact(path)
    invalid = _sample()
    invalid["qualityStatus"] = "UNKNOWN"
    request = ShadowComparisonRequest(
        requestId="shadow-1",
        artifactDigest=digest,
        featureSpecDigest=FEATURE_SPEC_DIGEST,
        baselineModelName="rule-baseline",
        baselineModelVersion="rule-baseline-2026-08",
        samples=[_sample(), invalid],
    )

    result = compare_shadow(request, LinearArtifactStore(path))

    assert result.status == "COMPLETED"
    assert result.candidate_artifact_digest == digest
    assert result.coverage_count == 1
    assert result.failed_snapshot_count == 1
    assert result.failure_rate == 0.5


def test_training_contract_rejects_unversioned_timeframe_or_horizon():
    base = {
        "requestId": "training-1",
        "modelName": "signal-model",
        "modelVersion": "candidate-1",
        "datasetManifestId": "manifest-1",
        "featureSpecDigest": FEATURE_SPEC_DIGEST,
        "seed": 42,
        "symbols": ["BTC-USDT"],
        "lookbackDays": 30,
    }

    assert TrainingJobRequest.model_validate(base).horizon_minutes == 30
    with pytest.raises(ValueError):
        TrainingJobRequest.model_validate({**base, "horizonMinutes": 15})
    with pytest.raises(ValueError):
        TrainingJobRequest.model_validate({**base, "timeframe": "5m"})
