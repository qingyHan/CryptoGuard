import pytest
from pydantic import ValidationError

from crypto_cognition_sidecar.llm.schemas import LlmPurpose, LlmRequest


@pytest.mark.parametrize("budget_tokens", [0, -1, 200_001])
def test_budget_tokens_reject_values_that_could_bypass_or_overflow_budget(budget_tokens):
    with pytest.raises(ValidationError):
        LlmRequest(purpose=LlmPurpose.GENERIC, budget_tokens=budget_tokens)
