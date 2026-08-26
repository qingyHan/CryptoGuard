import pytest
from pydantic import ValidationError

from crypto_cognition_sidecar.llm.cache import compute_cache_key
from crypto_cognition_sidecar.llm.schemas import LlmPurpose, LlmRequest


def test_cache_key_changes_when_tool_contract_changes():
    base = {
        "type": "function",
        "function": {
            "name": "query_kline",
            "description": "read candles",
            "parameters": {"type": "object", "properties": {"limit": {"type": "integer"}}},
        },
    }
    changed = {
        **base,
        "function": {
            **base["function"],
            "parameters": {
                "type": "object",
                "properties": {"limit": {"type": "integer", "maximum": 120}},
            },
        },
    }
    first = LlmRequest(
        purpose=LlmPurpose.AGENT_REASONER, messages=[{"role": "user", "content": "x"}], tools=[base]
    )
    second = LlmRequest(
        purpose=LlmPurpose.AGENT_REASONER,
        messages=[{"role": "user", "content": "x"}],
        tools=[changed],
    )

    assert compute_cache_key(first) != compute_cache_key(second)


@pytest.mark.parametrize("budget_tokens", [0, -1, 200_001])
def test_budget_tokens_reject_values_that_could_bypass_or_overflow_budget(budget_tokens):
    with pytest.raises(ValidationError):
        LlmRequest(purpose=LlmPurpose.GENERIC, budget_tokens=budget_tokens)
