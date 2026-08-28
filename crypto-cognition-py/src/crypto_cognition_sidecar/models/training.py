"""受控训练任务的 HTTP 接纳契约。

API 只接收白名单参数并记录“未调度”状态；训练必须由独立 worker 执行，
因此这里不接受 shell、脚本、URL 或任意超参数，也不在请求线程启动进程。
"""

from __future__ import annotations

import hashlib
from datetime import UTC, datetime
from typing import Literal

from pydantic import Field, field_validator

from crypto_cognition_sidecar.models.inference import ModelSchema


class TrainingJobRequest(ModelSchema):
    request_id: str = Field(min_length=1, max_length=128)
    model_name: str = Field(min_length=1, max_length=64, pattern=r"^[A-Za-z0-9][A-Za-z0-9._-]*$")
    model_version: str = Field(
        min_length=1, max_length=128, pattern=r"^[A-Za-z0-9][A-Za-z0-9._-]*$"
    )
    dataset_manifest_id: str = Field(
        min_length=1, max_length=128, pattern=r"^[A-Za-z0-9][A-Za-z0-9._:-]*$"
    )
    feature_spec_digest: str = Field(min_length=64, max_length=64, pattern=r"^[0-9a-fA-F]{64}$")
    seed: int = Field(ge=0, le=2**31 - 1)
    timeframe: Literal["1m"] = "1m"
    symbols: list[str] = Field(min_length=1, max_length=10)
    lookback_days: int = Field(ge=1, le=180)
    # 请求必须与当前唯一可部署工件契约一致；其他周期或预测窗口需建立新规范。
    horizon_minutes: Literal[30] = 30

    @field_validator("symbols")
    @classmethod
    def validate_symbols(cls, values: list[str]) -> list[str]:
        normalized = [value.strip().upper() for value in values]
        if any(
            not value or len(value) > 32 or not value.replace("-", "").replace("_", "").isalnum()
            for value in normalized
        ):
            raise ValueError("symbols contain unsupported values")
        if len(set(normalized)) != len(normalized):
            raise ValueError("symbols must be unique")
        return normalized


class TrainingJobStatus(ModelSchema):
    job_id: str
    request_id: str
    status: Literal["NOT_SCHEDULED", "QUEUED", "RUNNING", "COMPLETED", "FAILED"]
    reason: str | None = None
    submitted_at: datetime


def unscheduled_status(request: TrainingJobRequest) -> TrainingJobStatus:
    digest = hashlib.sha256(request.request_id.encode("utf-8")).hexdigest()[:24]
    return TrainingJobStatus(
        job_id=f"training-{digest}",
        request_id=request.request_id,
        status="NOT_SCHEDULED",
        reason="training_worker_not_configured",
        submitted_at=datetime.now(UTC),
    )
