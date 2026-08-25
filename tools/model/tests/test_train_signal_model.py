from __future__ import annotations

import numpy as np

from tools.model.train_signal_model import TrainingDataset, split_dataset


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

    X_train, X_test, y_train, y_test = split_dataset(dataset)

    assert X_train[:, 0].max() < X_test[:, 0].min()
    assert X_test[:, 0].min() - X_train[:, 0].max() == 4
    assert set(y_train.tolist()) == {0, 1}
    assert set(y_test.tolist()) == {0, 1}
    assert dataset.metadata["validation"]["method"] == "CHRONOLOGICAL_PURGED_HOLDOUT"
