"""CEP 自然语言的显式约束：确定性编译和模型结果核对共用同一个来源。"""

import re
from dataclasses import dataclass
from decimal import Decimal

from .contracts import (
    INTERVAL_MINUTES,
    MAX_CONDITIONS_PER_STEP,
    MAX_STEPS,
    MAX_WINDOW_MINUTES,
    normalize_symbol,
    validate_rule,
)

_NUMBER = r"(?:[0-9]+(?:\.[0-9]+)?|\.[0-9]+)"
_WINDOW = re.compile(
    rf"({_NUMBER})\s*(分钟|分|小时|天|minutes?|mins?|hours?|hrs?|days?|[mhd])(?![A-Za-z])", re.I
)
_SEQUENCE = re.compile(r"然后|随后|(?:\band\s+)?\bthen\b", re.I)
_AND = re.compile(r"并且|而且|且|同时|&&|\band\b", re.I)
_BOUND = r"(?:至少|不低于|超过|大于|高于|达到|>=|>|at\s+least|more\s+than|over|above|by|to)?"
_DECORATION = re.compile(
    r"when|if|\bin\b|notify\s+me|alert\s+me|please|过去|最近|当|如果|若|在|内|时|通知我|提醒我|告警|提醒|的|[,，。；;：:\s]",
    re.I,
)
_PAIR = re.compile(r"(?<![A-Za-z0-9])[A-Za-z0-9]{1,20}[-_/][A-Za-z0-9]{1,20}(?![A-Za-z0-9])")
_ASSET = re.compile(
    r"(?<![A-Za-z0-9])(?=[A-Z0-9]{1,20}(?![A-Za-z0-9]))(?=[A-Z0-9]*[A-Z])[A-Z0-9]+(?![A-Za-z0-9])"
)
_ENGLISH_WORDS = {"WHEN", "IF", "AND", "THEN", "PRICE", "VOLUME", "ABOVE", "BELOW", "IN", "I", "A"}
_CADENCE = re.compile(
    rf"({_NUMBER})\s*(分钟|小时|minutes?|mins?|hours?|[mh])\s*(?:K\s*线|candles?)", re.I
)
_SEQUENCE_LIMIT = re.compile(
    rf"(?:序列时限|序列限时|sequence\s+(?:limit|window))\s*{_WINDOW.pattern}", re.I
)
_QUANTITY = re.compile(rf"({_NUMBER})\s*(百万|万|千|亿|million|k)?", re.I)
_SCALE_POWERS = {"百万": 6, "万": 4, "千": 3, "亿": 8, "million": 6, "k": 3}


class UnsupportedCepSyntaxError(ValueError):
    """确定性语法未覆盖，可交由模型解释，但不能改变已解析的显式约束。"""


def _comparison(text: str) -> str | None:
    cues = {
        "GREATER_THAN_OR_EQUAL": r"至少|不低于|以上|>=|at\s+least",
        "LESS_THAN_OR_EQUAL": r"至多|不高于|以下|<=|at\s+most",
        "GREATER_THAN": r"超过|大于|(?<!不)高于|突破|>(?!=)|more\s+than|\bover\b|\babove\b|break",
        "LESS_THAN": r"(?<!不)低于|跌破|<(?!=)|\bbelow\b",
    }
    operators = [operator for operator, pattern in cues.items() if re.search(pattern, text, re.I)]
    if len(operators) > 1:
        raise ValueError("同一条件的比较边界有歧义，请明确严格或包含阈值")
    return operators[0] if operators else None


def _minutes(match: re.Match) -> int:
    value = match.group(1)
    if not value.isdigit():
        raise ValueError("时间窗必须使用整数分钟或小时")
    unit = match.group(2).lower()
    multiplier = (
        60
        if unit in {"小时", "h", "hour", "hours", "hr", "hrs"}
        else 1440
        if unit in {"天", "d", "day", "days"}
        else 1
    )
    minutes = int(value) * multiplier
    if not 1 <= minutes <= MAX_WINDOW_MINUTES:
        raise ValueError("时间窗必须在 1 到 1440 分钟之间")
    return minutes


def _preflight(text: str) -> None:
    if not text or len(text) > 4000:
        raise ValueError("规则描述必须包含 1 到 4000 个字符")
    for match in _WINDOW.finditer(text):
        _minutes(match)
    affirmative = text.replace("不低于", "").replace("不高于", "")
    if re.search(r"或者|或|\bor\b|不|无|未|非|\bnot\b", affirmative, re.I):
        raise ValueError("当前规则不支持或关系与否定条件")
    groups = _SEQUENCE.split(text)
    if len(groups) > MAX_STEPS or any(
        len(_AND.split(group)) > MAX_CONDITIONS_PER_STEP for group in groups
    ):
        raise ValueError("当前最多两个先后步骤，每步最多两个同时条件")


def _symbol(text: str, default_symbol: str) -> tuple[str, str]:
    fallback = normalize_symbol(default_symbol)
    if not re.fullmatch(r"[A-Z0-9]{1,20}-[A-Z0-9]{1,20}", fallback):
        raise ValueError("默认交易对必须使用安全的 BASE-QUOTE 格式")
    symbols: set[str] = set()

    pairs = list(_PAIR.finditer(text))
    masked = list(text)
    # 先保护完整交易对，再屏蔽时间词法，避免把 BTC5分钟 读成资产 BTC5。
    for match in pairs:
        masked[match.start() : match.end()] = " " * (match.end() - match.start())
    for match in _WINDOW.finditer(text):
        if not any(match.start() < pair.end() and pair.start() < match.end() for pair in pairs):
            masked[match.start() : match.end()] = " " * (match.end() - match.start())
    assets = list(_ASSET.finditer("".join(masked)))
    remainder = list(text)
    for match in pairs + assets:
        token = match.group()
        if token in _ENGLISH_WORDS:
            continue
        normalized = normalize_symbol(token)
        symbols.add(normalized if "-" in normalized else f"{normalized}-{fallback.split('-')[1]}")
        remainder[match.start() : match.end()] = " " * (match.end() - match.start())
    if len(symbols) > 1:
        raise ValueError("一条规则只能观察一个交易对")
    return next(iter(symbols), fallback), "".join(remainder)


def _condition(clause: str, inherited_window: int | None) -> dict:
    windows = list(_WINDOW.finditer(clause))
    if len(windows) > 1:
        raise ValueError("每个指标只能指定一个观察窗")
    window = _minutes(windows[0]) if windows else inherited_window or 1
    clause = _WINDOW.sub("", clause)
    patterns = (
        (
            "PRICE_SPIKE",
            rf"(?:涨幅|上涨|暴涨|涨|spikes?|surges?|rises?|increases?)\s*{_BOUND}\s*({_NUMBER})\s*(?:%|percent)(?:以上)?",
        ),
        (
            "PRICE_DROP",
            rf"(?:跌幅|下跌|暴跌|跌|drops?|falls?|decreases?)\s*{_BOUND}\s*({_NUMBER})\s*(?:%|percent)(?:以上)?",
        ),
        (
            "VOLUME_ANOMALY",
            rf"(?:成交量|放量|volume)\s*(?:暴涨|放大|增加|spikes?|surges?|increases?|is)?\s*{_BOUND}\s*({_NUMBER})\s*(?:倍|x|times)(?:以上)?",
        ),
        (
            "VOLATILITY_ANOMALY",
            rf"(?:振幅|volatility)\s*{_BOUND}\s*({_NUMBER})\s*(?:%|percent)(?:以上)?",
        ),
        ("PRICE_ABOVE", rf"(?:价格|price)?\s*(?:突破|高于|超过|above|breaks?)\s*({_NUMBER})"),
        ("PRICE_BELOW", rf"(?:价格|price)?\s*(?:跌破|低于|below)\s*({_NUMBER})"),
    )
    for kind, pattern in patterns:
        match = re.search(pattern, clause, re.I)
        if match is None:
            continue
        remainder = clause[: match.start()] + clause[match.end() :]
        if _DECORATION.sub("", remainder):
            raise UnsupportedCepSyntaxError("无法完整解释该指标条件")
        phrase = match.group()
        operator = _comparison(phrase) or (
            "LESS_THAN_OR_EQUAL" if kind == "PRICE_BELOW" else "GREATER_THAN_OR_EQUAL"
        )
        condition = {"conditionType": kind, "operator": operator, "value": match.group(1)}
        if kind not in {"PRICE_ABOVE", "PRICE_BELOW"}:
            condition["observationWindowMinutes"] = window
        elif windows:
            raise ValueError("绝对价格条件不使用观察窗")
        return condition
    raise UnsupportedCepSyntaxError("当前表达超出确定性编译语法")


@dataclass(frozen=True)
class CepClause:
    text: str
    window_minutes: int
    explicit_window: bool

    def condition(self) -> dict:
        return _condition(self.text, self.window_minutes)

    def validate_model(self, condition: dict) -> None:
        kind = condition["conditionType"]
        absolute = kind in {"PRICE_ABOVE", "PRICE_BELOW"}
        if absolute and self.explicit_window:
            raise ValueError("模型丢失了原句的指标观察窗")
        if not absolute and condition["observationWindowMinutes"] != self.window_minutes:
            raise ValueError("模型改变了原句的指标观察窗")
        text = _WINDOW.sub("", self.text)
        operator = _comparison(text)
        if operator is not None and condition["operator"] != operator:
            raise ValueError("模型改变了原句的比较方向或边界")
        if re.search(r"%|\bpercent\b", text, re.I) and kind not in {
            "PRICE_SPIKE",
            "PRICE_DROP",
            "VOLATILITY_ANOMALY",
        }:
            raise ValueError("模型把百分比改成了其他指标")
        if (
            re.search(rf"{_NUMBER}\s*(?:x|times)(?![A-Za-z])|倍", text, re.I)
            and kind != "VOLUME_ANOMALY"
        ):
            raise ValueError("模型把放量倍数改成了其他指标")
        quantities = list(_QUANTITY.finditer(text))
        if len(quantities) == 1:
            quantity = quantities[0]
            sign, digits, exponent = Decimal(quantity.group(1)).as_tuple()
            if not isinstance(exponent, int):
                raise ValueError("原句的数值阈值必须有限")
            expected = Decimal(
                (sign, digits, exponent + _SCALE_POWERS.get((quantity.group(2) or "").lower(), 0))
            )
            if Decimal(condition["value"]) != expected:
                raise ValueError("模型改变了原句的数值阈值")
        try:
            expected_condition = self.condition()
        except UnsupportedCepSyntaxError:
            return
        expected_value = expected_condition.pop("value")
        actual = {key: value for key, value in condition.items() if key != "value"}
        if actual != expected_condition or Decimal(condition["value"]) != Decimal(expected_value):
            raise ValueError("模型改变了已识别条件的方向或边界")


@dataclass(frozen=True)
class CepLanguage:
    text: str
    symbol: str
    interval: str
    sequence_window_minutes: int | None
    groups: tuple[tuple[CepClause, ...], ...]

    @classmethod
    def parse(cls, text: str, default_symbol: str, default_sequence_window: int) -> "CepLanguage":
        _preflight(text)
        limits = list(_SEQUENCE_LIMIT.finditer(text))
        if len(limits) > 1:
            raise ValueError("一条规则只能指定一个序列时限")
        sequence = _minutes(limits[0]) if limits else default_sequence_window
        remainder = _SEQUENCE_LIMIT.sub("", text)
        cadences = list(_CADENCE.finditer(remainder))
        cadence_minutes = {_minutes(match) for match in cadences}
        if len(cadence_minutes) > 1:
            raise ValueError("一条规则只能使用一个 K 线周期")
        cadence = next(iter(cadence_minutes), INTERVAL_MINUTES["1m"])
        intervals = {minutes: interval for interval, minutes in INTERVAL_MINUTES.items()}
        if cadence not in intervals:
            raise ValueError("不支持的 K 线周期")
        remainder = _CADENCE.sub("", remainder)
        symbol, remainder = _symbol(remainder, default_symbol)
        groups = []
        for group in _SEQUENCE.split(remainder):
            clauses = _AND.split(group)
            first_window = _WINDOW.search(clauses[0])
            inherited = (
                _minutes(first_window)
                if first_window and not _DECORATION.sub("", clauses[0][: first_window.start()])
                else None
            )
            parsed = []
            for clause in clauses:
                windows = list(_WINDOW.finditer(clause))
                if len(windows) > 1:
                    raise ValueError("每个指标只能指定一个观察窗")
                window = _minutes(windows[0]) if windows else inherited or cadence
                clean = _WINDOW.sub("", clause)
                _comparison(clean)
                if re.search(r"[-负]\s*\d", clean):
                    raise ValueError("请用正数涨幅或跌幅表达条件")
                if len(list(_QUANTITY.finditer(clean))) != 1:
                    raise ValueError("每个条件必须有一个明确数字阈值，多个条件请用连接词分开")
                parsed.append(CepClause(clause, window, bool(windows)))
            groups.append(tuple(parsed))
        if len(groups) == 1 and limits:
            raise ValueError("单步条件不使用序列时限")
        return cls(
            text, symbol, intervals[cadence], sequence if len(groups) == 2 else None, tuple(groups)
        )

    def deterministic_rule(self) -> dict:
        rule = {
            "schemaVersion": 2,
            "ruleName": self.text[:160],
            "symbol": self.symbol,
            "interval": self.interval,
            "steps": [
                {
                    "patternName": f"step{index + 1}",
                    "conditions": [clause.condition() for clause in group],
                }
                for index, group in enumerate(self.groups)
            ],
        }
        if self.sequence_window_minutes is not None:
            rule["sequenceWindowMinutes"] = self.sequence_window_minutes
        return validate_rule(rule)

    def validate_model(self, rule: dict) -> None:
        if rule["symbol"] != self.symbol or rule["interval"] != self.interval:
            raise ValueError("模型改变了原句或上下文的交易对／周期")
        if rule.get("sequenceWindowMinutes") != self.sequence_window_minutes:
            raise ValueError("模型改变了原句或策略的序列时限")
        if len(rule["steps"]) != len(self.groups):
            raise ValueError("模型改变了规则先后结构")
        for step, group in zip(rule["steps"], self.groups, strict=True):
            if len(step["conditions"]) != len(group):
                raise ValueError("模型改变了规则同时条件数")
            for condition, clause in zip(step["conditions"], group, strict=True):
                clause.validate_model(condition)
