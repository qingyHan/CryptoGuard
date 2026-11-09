"""Java → 侧车的线上格式契约（N-02）。

样例 ``fixtures/java_why_request.json`` 由 Java 端
``CognitionSidecarWireContractTest`` 逐字段比对真实请求体保证一致；
这里用侧车自己的 Pydantic 模型校验同一份样例。
"""

import json
from datetime import UTC
from pathlib import Path

import pytest
from pydantic import ValidationError

from crypto_cognition_sidecar.api.contracts import WhyRequest

FIXTURE = Path(__file__).parent / "fixtures" / "java_why_request.json"


def _load() -> dict:
    return json.loads(FIXTURE.read_text(encoding="utf-8"))


def test_java_why_request_fixture_is_accepted_and_normalized_to_utc() -> None:
    request = WhyRequest.model_validate(_load())

    assert request.trigger.trigger_time.tzinfo is not None
    assert request.trigger.trigger_time.utcoffset() == UTC.utcoffset(None)
    assert request.ranked_nodes[0].created_at.isoformat() == "2026-11-02T08:11:13+00:00"


def test_offsetless_timestamp_from_java_is_still_rejected() -> None:
    payload = _load()
    payload["trigger"]["triggerTime"] = "2026-11-02T08:11:12.931"

    with pytest.raises(ValidationError):
        WhyRequest.model_validate(payload)
