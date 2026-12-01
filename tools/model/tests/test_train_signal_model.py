from __future__ import annotations

import hashlib
import json
from argparse import Namespace
from base64 import b64decode
from io import BytesIO
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

import numpy as np
import pytest

from tools.model import train_signal_model as trainer
from tools.model.train_signal_model import (
    TrainingDataset,
    normalize_features,
    split_dataset,
    validate_clickhouse_base_url,
)
from tools.model.verify_signal_model import check_manifest


def test_shared_feature_contract_fixes_training_vectors_and_artifact_specifications():
    from tools.model import generate_signal_model, verify_signal_model

    fixture = json.loads(
        (
            Path(__file__).resolve().parents[3] / "tests/fixtures/signal-feature-contract.json"
        ).read_text(encoding="utf-8")
    )
    expected_digest = hashlib.sha256(fixture["specification"].encode("utf-8")).hexdigest()
    assert (
        trainer.FEATURE_SPEC_DIGEST == generate_signal_model.FEATURE_SPEC_DIGEST == expected_digest
    )
    assert verify_signal_model.EXPECTED_FEATURE_SPEC_DIGEST == expected_digest
    cases = fixture["cases"]
    actual = normalize_features(
        np.asarray([row["rsi"] for row in cases]),
        np.asarray([row["macdRatio"] for row in cases]),
        np.asarray([row["volatility"] for row in cases]),
        [row["trend"] for row in cases],
    )
    np.testing.assert_allclose(actual, [row["expected"] for row in cases], rtol=0, atol=1e-12)


def test_split_dataset_is_chronological_and_purges_label_overlap():
    timestamps = np.repeat(np.arange(50), 2)
    labels = np.tile(np.asarray([0, 1]), 50)
    features = np.column_stack(
        [
            timestamps,
            labels,
            timestamps % 3,
            timestamps % 5,
        ]
    ).astype(np.float32)
    dataset = TrainingDataset(
        features=features,
        labels=labels,
        timestamps=timestamps,
        metadata={"timeframe": "1m", "horizonMinutes": 3},
    )

    x_train, x_test, y_train, y_test = split_dataset(dataset)

    assert x_train[:, 0].max() < x_test[:, 0].min()
    assert x_test[:, 0].min() - x_train[:, 0].max() == 4
    assert set(y_train.tolist()) == {0, 1}
    assert set(y_test.tolist()) == {0, 1}
    assert dataset.metadata["validation"]["method"] == "CHRONOLOGICAL_PURGED_HOLDOUT"


def test_normalize_features_rejects_invalid_market_facts():
    with pytest.raises(ValueError, match="realizedVolatility20"):
        normalize_features(
            np.asarray([50.0]),
            np.asarray([0.0]),
            np.asarray([-0.1]),
            ["FLAT"],
        )

    with pytest.raises(ValueError, match="trend"):
        normalize_features(
            np.asarray([50.0]),
            np.asarray([0.0]),
            np.asarray([0.1]),
            ["UNKNOWN"],
        )


def test_manifest_rejects_machine_specific_artifact_path(tmp_path):
    (tmp_path / "model.json").write_bytes(b"model")
    (tmp_path / "model_registry_manifest.json").write_text(
        '{"artifacts":{"model":"E:\\\\desktop\\\\model.json","modelSha256":"x"}}',
        encoding="utf-8",
    )
    errors = check_manifest(tmp_path, strict=True)
    assert any("not portable" in error for error in errors)


def test_clickhouse_url_requires_allowlisted_http_endpoint(monkeypatch):
    assert validate_clickhouse_base_url("HTTP://localhost:8123/") == "http://localhost:8123"

    with pytest.raises(ValueError, match="http or https"):
        validate_clickhouse_base_url("file:///etc/passwd")
    with pytest.raises(ValueError, match="embedded credentials"):
        validate_clickhouse_base_url("http://user:pass@localhost:8123")
    with pytest.raises(ValueError, match="not allowlisted"):
        validate_clickhouse_base_url("https://metadata.google.internal")

    monkeypatch.setenv("MODEL_TRAIN_ALLOWED_HOSTS", "warehouse.example.com")
    assert (
        validate_clickhouse_base_url("https://warehouse.example.com:8443/")
        == "https://warehouse.example.com:8443"
    )


def test_clickhouse_dataset_uses_decision_time_for_ordering_and_manifest(monkeypatch):
    rows = [
        {
            "stdSymbol": "BTC-USDT",
            "timeframe": "1m",
            "featureTs": "2026-01-01 00:00:00",
            "decisionTs": "2026-01-01 01:00:00",
            "rsi": 90,
            "macd_ratio": 0.002,
            "realized_volatility_20": 0.01,
            "trend": "UP",
            "label": 1,
            "featureVersion": "technical-1m",
        },
        {
            "stdSymbol": "BTC-USDT",
            "timeframe": "1m",
            "featureTs": "2026-01-01 00:01:00",
            "decisionTs": "2026-01-01 00:03:00",
            "rsi": 20,
            "macd_ratio": 0.002,
            "realized_volatility_20": 0.01,
            "trend": "UP",
            "label": 0,
            "featureVersion": "technical-1m",
        },
    ]
    monkeypatch.setattr(trainer, "clickhouse_query_json_each_row", lambda *args, **kwargs: rows)
    args = Namespace(
        timeframe="1m",
        symbols="BTC-USDT",
        horizon_minutes=30,
        feature_processing_delay_ms=120_000,
        lookback_days=3,
        limit=100,
        neutral_bps=5,
        regime_vol_threshold=0.04,
        regime_trend_threshold=0.002,
        regime_aware_labels=False,
        clickhouse_url="http://localhost:8123",
        database="test",
        clickhouse_user=None,
        clickhouse_password=None,
        clickhouse_timeout=30,
    )

    dataset = trainer.load_clickhouse_training_data(args)

    assert dataset.timestamps.tolist() == ["2026-01-01 00:03:00", "2026-01-01 01:00:00"]
    assert dataset.labels.tolist() == [0, 1]
    assert dataset.metadata["trainingWindow"] == "2026-01-01 00:03:00..2026-01-01 01:00:00"
    assert dataset.metadata["entryPriceRule"] == "DECISION_BAR_OPEN"
    assert dataset.metadata["exitPriceRule"] == "HORIZON_BAR_OPEN"


@pytest.mark.parametrize(
    ("user", "password", "credentials"),
    [
        ("trainer", "test-password", "trainer:test-password"),
        (None, "test-password", "default:test-password"),
    ],
)
def test_clickhouse_authentication_uses_a_header(monkeypatch, user, password, credentials):
    requests = []

    def open_query(request, timeout):
        requests.append(request)
        assert timeout == 8
        return BytesIO(b'{"count":1}\n')

    monkeypatch.setattr(trainer, "urlopen", open_query)
    rows = trainer.clickhouse_query_json_each_row(
        "http://localhost:8123",
        "training",
        "SELECT 1",
        user=user,
        password=password,
        timeout=8,
    )

    assert rows == [{"count": 1}]
    request = requests[0]
    assert parse_qs(urlsplit(request.full_url).query) == {
        "database": ["training"],
        "default_format": ["JSONEachRow"],
    }
    scheme, encoded = request.get_header("Authorization").split(" ", 1)
    assert scheme == "Basic"
    assert b64decode(encoded).decode("utf-8") == credentials
    assert request.data == b"SELECT 1"
