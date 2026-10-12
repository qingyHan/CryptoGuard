from pathlib import Path
import re


ROOT = Path(__file__).resolve().parents[1]
CANONICAL_DOCUMENT_DIRS = [
    "00-阅读指南",
    "01-快速入门",
    "02-技术深析",
    "03-实战指南",
    "04-面试手册",
    "05-治理与演进",
]


def canonical_document_text() -> str:
    files = [ROOT / "document" / "README.md"]
    for directory in CANONICAL_DOCUMENT_DIRS:
        files.extend((ROOT / "document" / directory).rglob("*.md"))
    return "\n".join(path.read_text(encoding="utf-8") for path in files)


def test_document_counts_follow_code_single_sources_of_truth():
    kafka_topics = (ROOT / "crypto-common" / "src" / "main" / "java" / "com" / "crypto"
                    / "common" / "constants" / "KafkaTopics.java").read_text(encoding="utf-8")
    job_root = ROOT / "crypto-flink-jobs" / "src" / "main" / "java" / "com" / "crypto" / "flink" / "job"
    job_entries = [path for path in job_root.glob("*.java")
                   if "public static void main(" in path.read_text(encoding="utf-8")]

    assert kafka_topics.count("new TopicContract(") == 14
    assert len(job_entries) == 11

    docs = canonical_document_text()
    assert "14 个登记 TopicContract" in docs
    assert "ACTIVE 5、PRODUCER_ONLY 5、MANUAL_REPLAY 1、OPTIONAL 2、EXTERNAL_ACCEPTANCE 1" in docs
    assert "11 个可执行的 Java 作业入口" in docs
    assert "5 个 Maven reactor 模块" in docs


def test_document_does_not_reintroduce_stale_counts_or_unproved_slo_claims():
    docs = canonical_document_text()
    forbidden = {
        r"Kafka\s*\(?9\s*(?:个|Topics?|TopicContract)": "旧 Kafka Topic 数",
        r"7\s*核心\s*\+\s*2\s*可选": "旧 Flink 作业数",
        r"(?:处理延迟|端到端延迟)\s*<\s*200\s*ms": "无压测证据的端到端延迟",
        r"(?:系统全年可用性|可用性)\s*99\.(?:95|99)%": "无 SLI 报告的可用性",
        r"LLM\s*幻觉率\s*(?:降低到\s*)?<\s*5%": "无 golden set 的模型质量",
        r"日处理数据\s*~?100GB": "无运行统计的吞吐量",
    }
    violations = [label for pattern, label in forbidden.items() if re.search(pattern, docs)]
    assert not violations, f"canonical document contains stale/unproved claims: {violations}"


def test_document_does_not_reintroduce_a_versioned_trade_event_type():
    docs = canonical_document_text()
    retired_suffix = "V" + str(2)
    forbidden = (
        "TradeEvent" + retired_suffix,
        "TradeEvent " + retired_suffix,
        "trade-event-" + retired_suffix.lower(),
        "V1 实时/" + retired_suffix + " 归档",
    )
    violations = [token for token in forbidden if token in docs]
    assert not violations, f"canonical document contains retired trade contract markers: {violations}"
