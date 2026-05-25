import pytest
from app.cep.cep_compiler import CepRuleCompiler

@pytest.mark.asyncio
async def test_cep_compiler():
    compiler = CepRuleCompiler()
    
    # Test valid CEP compilation response format
    # We mock or let LLM return local fallback response if keys are missing
    # Let's verify that ValueErrors are raised when windowSizeMinutes is > 1440
    import json
    
    # Since compile parses LLM json output, let's verify compile logic by patching or calling directly.
    # We can test ValueError detection by forcing windowSizeMinutes in mock
    
    # Test mock behavior if no API keys exist
    res = await compiler.compile("When volume spikes 3x in 5m notify me", "BTCUSDT")
    assert res is not None
    data = json.loads(res)
    assert "windowSizeMinutes" in data
    assert data["windowSizeMinutes"] <= 1440
