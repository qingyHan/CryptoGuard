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
    assert data["interval"] == "1m"


@pytest.mark.asyncio
async def test_cep_compiler_rejects_inverted_price_drop_operator(monkeypatch):
    async def invalid_rule(**_kwargs):
        class Response:
            content = (
                '{"ruleName":"跌幅告警","symbol":"BTCUSDT",'
                '"windowSizeMinutes":5,"steps":[{"patternName":"current",'
                '"conditionType":"PRICE_DROP","operator":"LESS_THAN","value":"2"}]}'
            )

        return Response()

    monkeypatch.setattr(
        "crypto_cognition_sidecar.cep.compiler.complete_llm",
        invalid_rule,
    )

    with pytest.raises(ValueError, match="PRICE_DROP"):
        await CepRuleCompiler().compile("BTC 下跌 2%", "BTCUSDT")


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "invalid_fragment, expected",
    [
        ('"patternName":"../bad"', "patternName"),
        ('"value":"1e100000"', "1e18"),
    ],
)
async def test_cep_compiler_rejects_runtime_incompatible_rule(
    monkeypatch, invalid_fragment, expected
):
    valid = (
        '{"ruleName":"价格告警","symbol":"BTCUSDT","windowSizeMinutes":5,'
        '"steps":[{"patternName":"current","conditionType":"PRICE_ABOVE",'
        '"operator":"GREATER_THAN","value":"2"}]}'
    )

    async def invalid_rule(**_kwargs):
        class Response:
            content = valid.replace(
                '"patternName":"current"' if "patternName" in invalid_fragment else '"value":"2"',
                invalid_fragment,
            )

        return Response()

    monkeypatch.setattr(
        "crypto_cognition_sidecar.cep.compiler.complete_llm",
        invalid_rule,
    )

    with pytest.raises(ValueError, match=expected):
        await CepRuleCompiler().compile("BTC 高于 2", "BTCUSDT")


@pytest.mark.asyncio
async def test_cep_compiler_rejects_unsupported_kline_interval(monkeypatch):
    async def invalid_rule(**_kwargs):
        class Response:
            content = (
                '{"ruleName":"bad interval","symbol":"BTCUSDT","interval":"30s",'
                '"windowSizeMinutes":5,"steps":[{"patternName":"current",'
                '"conditionType":"PRICE_ABOVE","operator":"GREATER_THAN","value":"2"}]}'
            )

        return Response()

    monkeypatch.setattr(
        "crypto_cognition_sidecar.cep.compiler.complete_llm",
        invalid_rule,
    )

    with pytest.raises(ValueError, match="interval"):
        await CepRuleCompiler().compile("BTC 30 秒 K 线高于 2", "BTCUSDT")


@pytest.mark.asyncio
async def test_cep_compiler_rejects_unknown_ir_fields(monkeypatch):
    async def invalid_rule(**_kwargs):
        class Response:
            content = (
                '{"ruleName":"价格告警","symbol":"BTCUSDT",'
                '"windowSizeMinutes":5,"unexpected":"execute",'
                '"steps":[{"patternName":"current","conditionType":"PRICE_ABOVE",'
                '"operator":"GREATER_THAN","value":"2"}]}'
            )

        return Response()

    monkeypatch.setattr(
        "crypto_cognition_sidecar.cep.compiler.complete_llm",
        invalid_rule,
    )

    with pytest.raises(ValueError, match="顶层字段"):
        await CepRuleCompiler().compile("BTC 高于 2", "BTCUSDT")


@pytest.mark.asyncio
async def test_cep_compiler_falls_back_when_the_llm_answers_non_json(monkeypatch, caplog):
    """C-08：模型回答不是 JSON 时走确定性编译并记下原因，不当作用户输入错误（400）。"""
    import json

    async def prose(**_kwargs):
        class Response:
            content = "当然可以！这条规则的意思是成交量放大 3 倍……"

        return Response()

    monkeypatch.setattr("crypto_cognition_sidecar.cep.compiler.complete_llm", prose)

    with caplog.at_level("WARNING"):
        res = await CepRuleCompiler().compile("When volume spikes 3x in 5m notify me", "BTCUSDT")

    data = json.loads(res)
    assert data["steps"][0]["conditionType"] == "VOLUME_ANOMALY"
    assert data["windowSizeMinutes"] == 5
    assert any("not JSON" in record.getMessage() for record in caplog.records)


@pytest.mark.asyncio
async def test_cep_compiler_non_json_answer_with_an_unparseable_rule_is_still_refused(monkeypatch):
    async def prose(**_kwargs):
        class Response:
            content = "I cannot help with that."

        return Response()

    monkeypatch.setattr("crypto_cognition_sidecar.cep.compiler.complete_llm", prose)

    with pytest.raises(ValueError):
        await CepRuleCompiler().compile("make it good", "BTCUSDT")
