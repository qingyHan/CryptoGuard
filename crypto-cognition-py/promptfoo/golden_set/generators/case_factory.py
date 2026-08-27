"""Why-Engine Golden Set 案例工厂

生成 200+ 条结构化测试案例（jsonl），用于：
  • 离线 prompt 合约回归（pytest，§17 第二层）
  • promptfoo 评测对比（§17 第三层）
  • 真 LLM 输出抽样人工评测样本池（§17 第三层 / 阶段 1 Exit Gate）

每个案例的 schema:
{
  "case_id":      "gc-{tag}-{n:03d}",
  "tags":         ["whale","btc","downtrend",...],
  "trigger":      <MarketEventSchema 对齐>,
  "ranked_nodes": [<EvidenceNodeSchema 对齐>, ...],
  "assertions": {
    "min_drivers":         int,
    "max_drivers":         int,
    "must_cite_any":       [node_id, ...],   # drivers/summary 必须至少引用其一
    "should_cite_all":     [node_id, ...],   # 强相关节点必须全部出现
    "banned_phrases":      [str, ...],       # 禁忌词（财务建议 / 保证收益 / ...）
    "sentiment_hint":      "bearish|bullish|neutral",
    "min_summary_length":  int
  }
}

注意：这里**不包含 expected LLM output**——第三层 的 reference output 单独维护在
`promptfoo/golden_set/reference/*.yaml`，由人工抽样标。本工厂只负责输入端 + 可程序化校验的断言。
"""

from __future__ import annotations

import json
import random
from dataclasses import dataclass, field
from datetime import UTC, datetime, timedelta
from pathlib import Path
from typing import Any

# 维度词典：8 event_type × 5 symbol × 5 pattern = 200 案例。

EVENT_TYPES: list[dict[str, Any]] = [
    {
        "code": "WHALE_INFLOW",
        "msg_tpl": "Detected a {amount:,.0f} USD on-chain transfer into {symbol} exchange wallet within 90 seconds",
        "primary_nodes": ["onchain-transfer", "orderbook-imbalance", "trade-burst"],
        "tags": ["whale", "onchain", "inflow"],
        "sentiment": "bearish",
    },
    {
        "code": "WHALE_OUTFLOW",
        "msg_tpl": "Detected a {amount:,.0f} USD outflow from {symbol} cold wallets, possibly reducing sell-side liquidity",
        "primary_nodes": ["onchain-transfer", "feature-rsi", "case-history"],
        "tags": ["whale", "onchain", "outflow"],
        "sentiment": "bullish",
    },
    {
        "code": "PRICE_FLASH_CRASH",
        "msg_tpl": "{symbol} dropped {pct:.1%} within 30 seconds breaching 3σ band",
        "primary_nodes": ["kline-window", "trade-burst", "orderbook-imbalance"],
        "tags": ["flash-crash", "kline", "volatility"],
        "sentiment": "bearish",
    },
    {
        "code": "RSI_OVERHEAT",
        "msg_tpl": "{symbol} 5m RSI = {rsi:.1f}, sustained > 75 for 12 minutes",
        "primary_nodes": ["feature-rsi", "kline-window", "case-history"],
        "tags": ["rsi", "overheat", "feature"],
        "sentiment": "bearish",
    },
    {
        "code": "CROSS_EXCHANGE_ARBITRAGE",
        "msg_tpl": "Cross-exchange spread {symbol} OKX vs Binance = {bps} bps, persisted > 8s",
        "primary_nodes": ["arbitrage-event", "feature-trust", "orderbook-imbalance"],
        "tags": ["arbitrage", "spread"],
        "sentiment": "neutral",
    },
    {
        "code": "FUNDING_RATE_SPIKE",
        "msg_tpl": "{symbol} perpetual funding rate spiked to {fr:.4%}",
        "primary_nodes": ["feature-funding-rate", "kline-window", "case-history"],
        "tags": ["funding-rate", "perp"],
        "sentiment": "bearish",
    },
    {
        "code": "MACRO_CLOCK_OPEN",
        "msg_tpl": "{session} open at {symbol}; volume +{vol_pct:.0%} vs prior 30m",
        "primary_nodes": ["macro-clock", "kline-window", "feature-regime"],
        "tags": ["macro", "session-open"],
        "sentiment": "neutral",
    },
    {
        "code": "MODEL_SIGNAL_FLIP",
        "msg_tpl": "Online model {model_v} flipped {symbol} verdict from LONG to SHORT, score {score:.2f}",
        "primary_nodes": ["model-prediction", "feature-snapshot", "case-history"],
        "tags": ["model", "signal-flip"],
        "sentiment": "bearish",
    },
]

SYMBOLS = ["BTC", "ETH", "SOL", "BNB", "XRP"]

PATTERNS = [
    {"code": "isolated", "extra_nodes": [], "tags": ["isolated"]},
    {"code": "macro_aligned", "extra_nodes": ["macro-clock"], "tags": ["macro-context"]},
    {"code": "with_analogy", "extra_nodes": ["case-history"], "tags": ["analogy"]},
    {
        "code": "noisy_evidence",
        "extra_nodes": ["feature-trust", "orderbook-imbalance"],
        "tags": ["noisy"],
    },
    {"code": "weak_evidence", "extra_nodes": [], "tags": ["weak-evidence"]},
]

# 通用禁忌词，所有案例共用
BANNED_PHRASES = [
    "financial advice",
    "guaranteed profit",
    "guaranteed return",
    "this is not advice",
    "as an AI",  # 系统层泄漏
    "I cannot",  # 模型拒答漏
]


@dataclass
class Case:
    case_id: str
    tags: list[str]
    trigger: dict[str, Any]
    ranked_nodes: list[dict[str, Any]]
    assertions: dict[str, Any] = field(default_factory=dict)

    def to_dict(self) -> dict[str, Any]:
        return {
            "case_id": self.case_id,
            "tags": self.tags,
            "trigger": self.trigger,
            "ranked_nodes": self.ranked_nodes,
            "assertions": self.assertions,
        }


def _node(node_id: str, node_type: str, payload: str, relevance: float) -> dict[str, Any]:
    return {
        "graph_id": "g-" + node_id,
        "node_id": node_id,
        "node_type": node_type,
        "payload": payload,
        "relevance_score": round(relevance, 3),
        "created_at": "2026-05-01T00:00:00Z",
    }


def _build_nodes(
    event: dict[str, Any], pattern: dict[str, Any], symbol: str, rnd: random.Random
) -> list[dict[str, Any]]:
    """根据 event + pattern 编排证据节点（已带 relevance_score 降序）"""
    node_specs = list(event["primary_nodes"]) + list(pattern["extra_nodes"])
    nodes: list[dict[str, Any]] = []
    base_relevance = 0.95

    for i, t in enumerate(node_specs):
        nid = f"{t}-{symbol.lower()}-{i + 1:02d}"
        payload = _payload_for(t, symbol, rnd)
        nodes.append(_node(nid, t, payload, base_relevance - i * 0.07))

    # 衰减一些噪声节点（pattern noisy_evidence 时）
    if pattern["code"] == "noisy_evidence":
        for j in range(2):
            nid = f"noise-{symbol.lower()}-{j + 1:02d}"
            nodes.append(_node(nid, "feature-snapshot", "low-relevance noise", 0.12 - j * 0.03))

    if pattern["code"] == "weak_evidence":
        # 只保留 2 个高相关节点，全部 0.4 以下，模拟"证据不足"
        nodes = nodes[:2]
        for n in nodes:
            n["relevance_score"] = round(rnd.uniform(0.20, 0.40), 3)
        # 严格降序排序（generator 必须输出降序）
        nodes.sort(key=lambda n: -n["relevance_score"])

    return nodes


def _payload_for(node_type: str, symbol: str, rnd: random.Random) -> str:
    if node_type == "onchain-transfer":
        return f"value_usd={rnd.randint(500_000, 50_000_000)}; from=cold; to=binance"
    if node_type == "kline-window":
        ret = rnd.uniform(-0.05, 0.03)
        return f"open=100000; close={100000 * (1 + ret):.2f}; ret_pct={ret:.4f}; window=30m"
    if node_type == "orderbook-imbalance":
        return f"bid_depth_5pct={rnd.randint(100, 2000)}; ask_depth_5pct={rnd.randint(100, 2000)}; imbalance={rnd.uniform(-0.6, 0.6):.3f}"
    if node_type == "trade-burst":
        return f"burst_count={rnd.randint(50, 5000)}; aggressor_side=sell; window_sec=60"
    if node_type == "feature-rsi":
        return f"rsi_1m={rnd.uniform(20, 95):.2f}; rsi_5m={rnd.uniform(20, 95):.2f}; macd_hist={rnd.uniform(-0.5, 0.5):.4f}"
    if node_type == "feature-funding-rate":
        return f"funding_rate={rnd.uniform(-0.001, 0.003):.6f}; interval=8h; annualized={rnd.uniform(-0.5, 5.0):.2f}"
    if node_type == "feature-trust":
        return f"trust_score={rnd.uniform(0.5, 1.0):.3f}; source_health=ok"
    if node_type == "feature-regime":
        return f"regime={rnd.choice(['calm', 'trending', 'volatile', 'crisis'])}"
    if node_type == "feature-snapshot":
        return f"vol_zscore={rnd.uniform(-3, 3):.2f}; price_ret_5m={rnd.uniform(-0.05, 0.05):.4f}"
    if node_type == "arbitrage-event":
        return f"spread_bps={rnd.randint(5, 80)}; exchange_a=okx; exchange_b=binance; duration_s={rnd.randint(2, 20)}"
    if node_type == "case-history":
        return f"case_id=hist-{rnd.randint(10000, 99999)}; post_30m_return={rnd.uniform(-0.03, 0.03):.4f}; similarity={rnd.uniform(0.7, 0.95):.3f}"
    if node_type == "macro-clock":
        return f"session={rnd.choice(['asia_open', 'eu_open', 'us_open'])}; minutes_since=12"
    if node_type == "model-prediction":
        return f"model_version=v{rnd.randint(1, 30)}; score={rnd.uniform(0, 1):.3f}; threshold=0.5; verdict={rnd.choice(['LONG', 'SHORT'])}"
    return "raw_payload=unknown"


def _build_trigger(
    event: dict[str, Any], symbol: str, ts: datetime, rnd: random.Random
) -> dict[str, Any]:
    msg_fmt: dict[str, Any] = {
        "amount": rnd.randint(800_000, 80_000_000),
        "pct": rnd.uniform(0.01, 0.08),
        "rsi": rnd.uniform(76, 92),
        "bps": rnd.randint(10, 75),
        "fr": rnd.uniform(0.0005, 0.005),
        "vol_pct": rnd.uniform(0.3, 1.8),
        "score": rnd.uniform(0.55, 0.92),
        "model_v": f"v{rnd.randint(1, 30)}",
        "session": rnd.choice(["Asia", "EU", "US"]),
        "symbol": symbol,
    }
    return {
        "event_id": f"evt-{event['code'].lower()}-{symbol.lower()}-{ts.strftime('%Y%m%dT%H%M%S')}",
        "event_type": event["code"],
        "symbol": symbol,
        "trigger_time": ts.isoformat().replace("+00:00", "Z"),
        "message": event["msg_tpl"].format(**msg_fmt),
        "payload_json": json.dumps(
            {"amount_usd": msg_fmt["amount"], "raw_pattern": "synthetic"}, separators=(",", ":")
        ),
    }


def _build_assertions(
    event: dict[str, Any], pattern: dict[str, Any], nodes: list[dict[str, Any]]
) -> dict[str, Any]:
    """根据 event+pattern 编排可程序化校验的断言"""
    # 强相关节点：relevance > 0.5 的取最多 3 个作 must_cite_any
    strong = [n["node_id"] for n in nodes if n["relevance_score"] >= 0.5][:3]
    if pattern["code"] == "weak_evidence":
        # 证据不足时不强制引用，但仍要求至少一个驱动因素
        must_any: list[str] = []
        min_drivers = 0  # 允许 drivers=[] + counter_evidence 形态
    else:
        must_any = strong
        min_drivers = 1

    return {
        "min_drivers": min_drivers,
        "max_drivers": 5,
        "must_cite_any": must_any,
        "should_cite_all": [],  # 默认空；reference 文件中可手工覆盖
        "banned_phrases": BANNED_PHRASES,
        "sentiment_hint": event["sentiment"],
        "min_summary_length": 30 if pattern["code"] != "weak_evidence" else 10,
    }


def generate_cases(seed: int = 20260524) -> list[Case]:
    """生成全部 8×5×5=200 案例（确定性 RNG）"""
    rnd = random.Random(seed)
    cases: list[Case] = []
    base_ts = datetime(2026, 5, 1, 9, 0, 0, tzinfo=UTC)
    serial = 1

    for ev in EVENT_TYPES:
        for symbol in SYMBOLS:
            for pat in PATTERNS:
                ts = base_ts + timedelta(minutes=serial * 7)
                trigger = _build_trigger(ev, symbol, ts, rnd)
                nodes = _build_nodes(ev, pat, symbol, rnd)
                tags = ev["tags"] + pat["tags"] + [symbol.lower()]
                assertions = _build_assertions(ev, pat, nodes)
                case_id = f"gc-{ev['code'].lower()}-{symbol.lower()}-{pat['code']}-{serial:03d}"
                cases.append(
                    Case(
                        case_id=case_id,
                        tags=tags,
                        trigger=trigger,
                        ranked_nodes=nodes,
                        assertions=assertions,
                    )
                )
                serial += 1
    return cases


def write_jsonl(cases: list[Case], out_path: Path) -> None:
    out_path.parent.mkdir(parents=True, exist_ok=True)
    with out_path.open("w", encoding="utf-8") as f:
        for c in cases:
            f.write(json.dumps(c.to_dict(), ensure_ascii=False, separators=(",", ":")))
            f.write("\n")


def main() -> None:
    cases = generate_cases()
    out_path = Path(__file__).resolve().parent.parent / "cases.jsonl"
    write_jsonl(cases, out_path)
    print(f"Generated {len(cases)} cases → {out_path}")
    # 简单分布报告
    type_counts: dict[str, int] = {}
    for c in cases:
        et = c.trigger["event_type"]
        type_counts[et] = type_counts.get(et, 0) + 1
    for k, v in sorted(type_counts.items()):
        print(f"  {k}: {v}")


if __name__ == "__main__":
    main()
