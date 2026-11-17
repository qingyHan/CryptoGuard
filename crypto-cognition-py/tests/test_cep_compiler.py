"""同一 IR 语料与实际中文语义，不以字段存在代替编译正确。"""

import copy
import json
from pathlib import Path
from types import SimpleNamespace

import pytest
from prometheus_client import REGISTRY

from crypto_cognition_sidecar.cep.compiler import CepCompilerUnavailableError, CepRuleCompiler
from crypto_cognition_sidecar.cep.contracts import validate_rule
from crypto_cognition_sidecar.config import CepSettings, get_settings

CORPUS = json.loads(
    (Path(__file__).resolve().parents[2] / "tests/fixtures/cep-ir-v2-cases.json").read_text(
        encoding="utf-8"
    )
)


@pytest.mark.parametrize("case", CORPUS, ids=lambda case: case["name"])
def test_shared_python_java_ir_contract(case):
    rule = copy.deepcopy(case["rule"])
    if case["accepted"]:
        validate_rule(rule)
    else:
        with pytest.raises(ValueError):
            validate_rule(rule)


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "text,symbol,kind,window,value",
    [
        ("BTC 5分钟内上涨1%", "BTC-USDC", "PRICE_SPIKE", 5, "1"),
        ("ETH 10分钟内下跌2%", "ETH-USDC", "PRICE_DROP", 10, "2"),
        ("SOL 1小时成交量放大3倍", "SOL-USDC", "VOLUME_ANOMALY", 60, "3"),
        ("BTC 价格突破70000", "BTC-USDC", "PRICE_ABOVE", None, "70000"),
        ("ETH 30分钟涨幅0.5%", "ETH-USDC", "PRICE_SPIKE", 30, "0.5"),
        ("When volume spikes 3x in 5m notify me", "ADA-USDC", "VOLUME_ANOMALY", 5, "3"),
    ],
)
async def test_supported_language_preserves_asset_metric_and_window(
    monkeypatch, text, symbol, kind, window, value
):
    async def unused_model(**_kwargs):
        pytest.fail("supported deterministic grammar must not need an LLM")

    monkeypatch.setattr("crypto_cognition_sidecar.cep.compiler.complete_llm", unused_model)
    rule = json.loads(await CepRuleCompiler().compile(text, "ADA-USDC"))
    assert rule["symbol"] == symbol
    assert rule["schemaVersion"] == 2
    assert "sequenceWindowMinutes" not in rule
    condition = rule["steps"][0]["conditions"][0]
    assert condition["conditionType"] == kind
    assert condition.get("observationWindowMinutes") == window
    assert condition["value"] == value


@pytest.mark.asyncio
async def test_and_is_simultaneous_and_then_preserves_order_and_separate_windows():
    compiler = CepRuleCompiler()
    simultaneous = json.loads(await compiler.compile("BNB 5分钟上涨1%且成交量2倍", "BTC-USDT"))
    assert simultaneous["symbol"] == "BNB-USDT"
    assert len(simultaneous["steps"]) == 1
    assert [c["conditionType"] for c in simultaneous["steps"][0]["conditions"]] == [
        "PRICE_SPIKE",
        "VOLUME_ANOMALY",
    ]
    assert [c["observationWindowMinutes"] for c in simultaneous["steps"][0]["conditions"]] == [5, 5]
    ordered = json.loads(await compiler.compile("BTC价格突破70000然后5分钟成交量2倍", "BTC-USDT"))
    assert [s["conditions"][0]["conditionType"] for s in ordered["steps"]] == [
        "PRICE_ABOVE",
        "VOLUME_ANOMALY",
    ]
    assert ordered["steps"][1]["conditions"][0]["observationWindowMinutes"] == 5
    assert ordered["sequenceWindowMinutes"] == 10


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "text",
    [
        "BTC 48小时上涨5%",
        "BTC 25小时下跌1%",
        "BTC 0.5小时上涨1%",
        "BTC上涨1%或下跌1%",
        "BTC上涨1%且放量2倍且价格突破100",
        "BTC涨1%然后涨2%然后放量2倍",
    ],
)
async def test_unsupported_windows_and_logic_are_rejected_before_llm(monkeypatch, text):
    async def unused_model(**_kwargs):
        pytest.fail("invalid logic must not be reinterpreted by the model")

    monkeypatch.setattr("crypto_cognition_sidecar.cep.compiler.complete_llm", unused_model)
    with pytest.raises(ValueError):
        await CepRuleCompiler().compile(text, "BTC-USDT")


@pytest.mark.asyncio
async def test_defaults_are_owned_and_bound_by_python(monkeypatch):
    monkeypatch.setenv("COGNITION_CEP_DEFAULT_SYMBOL", "AVAX-USDC")
    monkeypatch.setenv("COGNITION_CEP_DEFAULT_SEQUENCE_WINDOW_MINUTES", "30")
    get_settings.cache_clear()
    rule = json.loads(await CepRuleCompiler().compile("上涨1%然后成交量2倍", None))
    assert rule["symbol"] == "AVAX-USDC"
    assert rule["sequenceWindowMinutes"] == 30
    with pytest.raises(ValueError):
        CepSettings(_env_file=None, default_sequence_window_minutes=1441)


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "text,operator",
    [
        ("BTC价格突破100", "GREATER_THAN"),
        ("BTC上涨超过1%", "GREATER_THAN"),
        ("BTC上涨至少1%", "GREATER_THAN_OR_EQUAL"),
        ("BTC价格低于100", "LESS_THAN"),
    ],
)
async def test_boundary_words_control_operator(text, operator):
    rule = json.loads(await CepRuleCompiler().compile(text, "BTC-USDT"))
    assert rule["steps"][0]["conditions"][0]["operator"] == operator


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "answer",
    [
        "当然可以",
        '{"schemaVersion":2,"schemaVersion":1}',
        json.dumps(CORPUS[0]["rule"] | {"unexpected": "execute"}),
        json.dumps(CORPUS[0]["rule"]).replace("GREATER_THAN", "LESS_THAN"),
    ],
)
async def test_invalid_model_rules_fail_as_upstream_errors_without_fabrication(
    monkeypatch, answer, caplog
):
    async def response(**_kwargs):
        return SimpleNamespace(content=answer)

    monkeypatch.setattr("crypto_cognition_sidecar.cep.compiler.complete_llm", response)
    with pytest.raises(CepCompilerUnavailableError):
        await CepRuleCompiler().compile("请识别过去5分钟总体收益超过1%", "BTC-USDT")
    assert any("invalid_model_rule" in record.getMessage() for record in caplog.records)
    assert all(answer not in record.getMessage() for record in caplog.records)


@pytest.mark.asyncio
async def test_valid_model_rule_is_validated_before_return(monkeypatch):
    async def response(**_kwargs):
        return SimpleNamespace(content=json.dumps(CORPUS[0]["rule"]))

    monkeypatch.setattr("crypto_cognition_sidecar.cep.compiler.complete_llm", response)
    rule = json.loads(await CepRuleCompiler().compile("请识别过去5分钟总体收益超过1%", "BTC-USDT"))
    assert rule == CORPUS[0]["rule"]


@pytest.mark.asyncio
@pytest.mark.parametrize("changed", ["symbol", "interval", "window", "metric", "threshold"])
async def test_model_cannot_change_explicit_source_semantics(monkeypatch, changed):
    rule = copy.deepcopy(CORPUS[0]["rule"])
    rule["symbol"] = "ETH-USDT"
    condition = rule["steps"][0]["conditions"][0]
    if changed == "symbol":
        rule["symbol"] = "BTC-USDT"
    elif changed == "interval":
        rule["interval"] = "5m"
    elif changed == "window":
        condition["observationWindowMinutes"] = 10
    elif changed == "metric":
        condition["conditionType"] = "VOLUME_ANOMALY"
    else:
        condition["value"] = "2"

    async def response(**_kwargs):
        return SimpleNamespace(content=json.dumps(rule))

    monkeypatch.setattr("crypto_cognition_sidecar.cep.compiler.complete_llm", response)
    with pytest.raises(CepCompilerUnavailableError):
        await CepRuleCompiler().compile("ETH 5分钟内整体收益超过1%", "BTC-USDT")


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "text,symbol,interval,window",
    [
        ("BTC5分钟内上涨1%", "BTC-USDT", "1m", 5),
        ("1000PEPE5分钟内上涨1%", "1000PEPE-USDT", "1m", 5),
        ("BTC 1小时K线上涨1%", "BTC-USDT", "1h", 60),
        ("ETH 过去1小时的5分钟K线上涨1%", "ETH-USDT", "5m", 60),
    ],
)
async def test_assets_cadence_and_observation_windows_are_independent(
    text, symbol, interval, window
):
    rule = json.loads(await CepRuleCompiler().compile(text, "BTC-USDT"))
    assert rule["symbol"] == symbol
    assert rule["interval"] == interval
    assert rule["steps"][0]["conditions"][0]["observationWindowMinutes"] == window


@pytest.mark.asyncio
async def test_explicit_sequence_deadline_does_not_change_observation_windows():
    rule = json.loads(
        await CepRuleCompiler().compile(
            "序列时限30分钟，BTC5分钟上涨1%然后10分钟成交量2倍", "BTC-USDT"
        )
    )
    assert rule["sequenceWindowMinutes"] == 30
    assert [step["conditions"][0]["observationWindowMinutes"] for step in rule["steps"]] == [5, 10]


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "text", ["BTC上涨超过1%以上", "BTC未来波动显著", "BTC涨幅超过-2%", "BTC上涨1%达到价格100"]
)
async def test_ambiguous_boundaries_missing_or_multiple_thresholds_are_not_invented(text):
    with pytest.raises(ValueError):
        await CepRuleCompiler().compile(text, "BTC-USDT")


@pytest.mark.asyncio
async def test_compilation_metrics_record_final_path_and_failure_reason(monkeypatch):
    def value(path, reason):
        return (
            REGISTRY.get_sample_value(
                "cognition_cep_compilations_total", {"path": path, "reason": reason}
            )
            or 0
        )

    before = value("deterministic", "none")
    await CepRuleCompiler().compile("BTC 5分钟上涨1%", "BTC-USDT")
    assert value("deterministic", "none") == before + 1
    before = value("failed", "input_invalid")
    with pytest.raises(ValueError):
        await CepRuleCompiler().compile("BTC 48小时上涨1%", "BTC-USDT")
    assert value("failed", "input_invalid") == before + 1

    async def invalid_response(**_kwargs):
        return SimpleNamespace(content="private-invalid-answer")

    monkeypatch.setattr("crypto_cognition_sidecar.cep.compiler.complete_llm", invalid_response)
    before = value("failed", "invalid_model_rule")
    with pytest.raises(CepCompilerUnavailableError):
        await CepRuleCompiler().compile("请识别过去5分钟总体收益超过1%", "BTC-USDT")
    assert value("failed", "invalid_model_rule") == before + 1


@pytest.mark.asyncio
@pytest.mark.parametrize("failure", ["unconfigured", "call_failed"])
async def test_model_unavailability_is_a_service_failure_with_a_final_metric(monkeypatch, failure):
    if failure == "call_failed":

        async def broken(**_kwargs):
            raise RuntimeError("synthetic-private-provider-details")

        monkeypatch.setattr("crypto_cognition_sidecar.cep.compiler.complete_llm", broken)
    reason = "model_unavailable" if failure == "unconfigured" else "call_failed"
    labels = {"path": "failed", "reason": reason}
    before = REGISTRY.get_sample_value("cognition_cep_compilations_total", labels) or 0
    with pytest.raises(CepCompilerUnavailableError) as caught:
        await CepRuleCompiler().compile("BTC 过去5分钟总体收益超过1%", "BTC-USDT")
    assert "synthetic-private-provider-details" not in str(caught.value)
    assert REGISTRY.get_sample_value("cognition_cep_compilations_total", labels) == before + 1
