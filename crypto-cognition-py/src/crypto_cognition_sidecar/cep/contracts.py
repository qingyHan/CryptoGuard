"""CEP IR v2 的跨语言输入边界；不包含自然语言推断。"""

import json
import re
from decimal import Decimal, InvalidOperation

SCHEMA_VERSION = 2
MAX_WINDOW_MINUTES = 1440
MAX_STEPS = 2
MAX_CONDITIONS_PER_STEP = 2
INTERVAL_MINUTES = {"1m": 1, "5m": 5, "15m": 15, "1h": 60}
SAFE_IDENTIFIER = re.compile(r"[A-Za-z][A-Za-z0-9_-]{0,63}")
OPERATORS = {
    "PRICE_SPIKE": {"GREATER_THAN", "GREATER_THAN_OR_EQUAL"},
    "PRICE_DROP": {"GREATER_THAN", "GREATER_THAN_OR_EQUAL"},
    "VOLATILITY_ANOMALY": {"GREATER_THAN", "GREATER_THAN_OR_EQUAL"},
    "VOLUME_ANOMALY": {"GREATER_THAN", "GREATER_THAN_OR_EQUAL"},
    "PRICE_ABOVE": {"GREATER_THAN", "GREATER_THAN_OR_EQUAL"},
    "PRICE_BELOW": {"LESS_THAN", "LESS_THAN_OR_EQUAL"},
}
DECIMAL = re.compile(r"[+-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[eE][+-]?[0-9]+)?")


def normalize_symbol(value: str) -> str:
    symbol = value.strip().upper().replace("_", "-").replace("/", "-")
    if "-" not in symbol:
        for quote in ("USDT", "USDC", "BUSD", "TUSD", "DAI", "BTC", "ETH"):
            if symbol.endswith(quote) and len(symbol) > len(quote):
                return f"{symbol[: -len(quote)]}-{quote}"
    return symbol


def _fields(node: object, allowed: set[str]) -> dict:
    if not isinstance(node, dict) or set(node) - allowed:
        raise ValueError("CEP 对象包含不支持的字段或类型")
    return node


def _text(node: dict, field: str) -> str:
    value = node.get(field)
    if not isinstance(value, str) or not value.strip():
        raise ValueError(f"{field} 必须是非空文本")
    return value.strip()


def _array(node: dict, field: str, maximum: int) -> list:
    value = node.get(field)
    if not isinstance(value, list) or not 1 <= len(value) <= maximum:
        raise ValueError(f"{field} 必须包含 1 到 {maximum} 项")
    return value


def _window(node: dict, field: str) -> int:
    value = node.get(field)
    if type(value) is not int or not 1 <= value <= MAX_WINDOW_MINUTES:
        raise ValueError(f"{field} 必须是 1 到 1440 分钟的整数")
    return value


def _threshold(value: object) -> str:
    if not isinstance(value, str) or not DECIMAL.fullmatch(value):
        raise ValueError("CEP value 必须是有限十进制字符串")
    try:
        number = Decimal(value)
    except InvalidOperation as exc:
        raise ValueError("CEP value 必须是有限十进制字符串") from exc
    # normalize() 依赖当前 Decimal context，会把长阈值提前舍入；直接检查数位。
    _, raw_digits, exponent = number.as_tuple()
    if not isinstance(exponent, int) or number < 0 or number > Decimal("1e18"):
        raise ValueError("CEP value 必须非负且不大于 1e18")
    digits = list(raw_digits)
    while len(digits) > 1 and digits[-1] == 0:
        digits.pop()
        exponent += 1
    if number != 0 and (len(digits) > 38 or max(0, -exponent) > 18):
        raise ValueError("CEP value 最多 38 位有效数字、18 位小数")
    return "0" if number == 0 else format(number, "f")


def validate_rule(root: object) -> dict:
    rule = _fields(
        root,
        {
            "schemaVersion",
            "ruleId",
            "ruleVersion",
            "ruleName",
            "symbol",
            "interval",
            "sequenceWindowMinutes",
            "steps",
        },
    )
    if type(rule.get("schemaVersion")) is not int or rule["schemaVersion"] != SCHEMA_VERSION:
        raise ValueError("schemaVersion 必须为 2，旧规则需重新编译")
    rule["ruleName"] = _text(rule, "ruleName")
    if len(rule["ruleName"]) > 160:
        raise ValueError("ruleName 最多 160 个字符")
    rule["symbol"] = normalize_symbol(_text(rule, "symbol"))
    if not re.fullmatch(r"[A-Z0-9]{1,20}-[A-Z0-9]{1,20}", rule["symbol"]):
        raise ValueError("symbol 必须是安全的 BASE-QUOTE 交易对")
    interval = _text(rule, "interval")
    if interval not in INTERVAL_MINUTES:
        raise ValueError("interval 必须是 1m、5m、15m 或 1h")
    rule["interval"] = interval
    for field, pattern in (
        ("ruleId", SAFE_IDENTIFIER),
        ("ruleVersion", re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]{0,63}")),
    ):
        if field in rule:
            value = _text(rule, field)
            if not pattern.fullmatch(value):
                raise ValueError(f"{field} 不是安全标识")
            rule[field] = value
    steps = _array(rule, "steps", MAX_STEPS)
    if len(steps) == 2:
        if _window(rule, "sequenceWindowMinutes") <= INTERVAL_MINUTES[interval]:
            raise ValueError("sequenceWindowMinutes 必须允许在严格时限内出现后一根 K 线")
    elif "sequenceWindowMinutes" in rule:
        raise ValueError("单步不接受 sequenceWindowMinutes")
    names: set[str] = set()
    for step in steps:
        _fields(step, {"patternName", "conditions"})
        name = _text(step, "patternName")
        if not SAFE_IDENTIFIER.fullmatch(name) or name in names:
            raise ValueError("patternName 必须是安全且唯一的标识")
        names.add(name)
        step["patternName"] = name
        for condition in _array(step, "conditions", MAX_CONDITIONS_PER_STEP):
            _fields(condition, {"conditionType", "operator", "value", "observationWindowMinutes"})
            kind = _text(condition, "conditionType")
            operator = _text(condition, "operator")
            if kind not in OPERATORS or operator not in OPERATORS[kind]:
                raise ValueError("不支持的 CEP conditionType/operator 组合")
            condition["conditionType"] = kind
            condition["operator"] = operator
            condition["value"] = _threshold(condition.get("value"))
            if kind in {"PRICE_ABOVE", "PRICE_BELOW"}:
                if "observationWindowMinutes" in condition:
                    raise ValueError("绝对价格不接受 observationWindowMinutes")
            elif _window(condition, "observationWindowMinutes") % INTERVAL_MINUTES[interval] != 0:
                raise ValueError("observationWindowMinutes 必须是 K 线周期的整数倍")
    if len(json.dumps(rule, ensure_ascii=False).encode("utf-8")) > 65536:
        raise ValueError("CEP IR 不能超过 65536 UTF-8 字节")
    return rule
