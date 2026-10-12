from __future__ import annotations

import numpy as np
import pytest
from tools.model.train_signal_model import (
    TrainingDataset,
    normalize_features,
    split_dataset,
    validate_clickhouse_base_url,
)
from tools.model.verify_signal_model import check_manifest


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
