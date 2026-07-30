import pytest

from crypto_cognition_sidecar.cep.compiler import CepRuleCompiler


@pytest.mark.asyncio
async def test_cep_compiler():
    compiler = CepRuleCompiler()

    # 无密钥时使用本地领域桩，并验证 CEP 编译结果的结构和窗口上限。
    import json

    res = await compiler.compile("When volume spikes 3x in 5m notify me", "BTCUSDT")
    assert res is not None
    data = json.loads(res)
    assert "windowSizeMinutes" in data
    assert data["windowSizeMinutes"] <= 1440
