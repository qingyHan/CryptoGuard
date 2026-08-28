from datetime import UTC, datetime

import pytest

from crypto_cognition_sidecar.agent.knowledge import (
    APPROVED_KNOWLEDGE,
    KnowledgeCatalog,
    KnowledgeEntry,
)
from crypto_cognition_sidecar.agent.orchestrator import AgentOrchestrator
from crypto_cognition_sidecar.agent.tool_registry import ToolRegistry


def test_catalog_returns_approved_hits_with_digest_and_cutoff():
    result = KnowledgeCatalog().search(
        "证据 provenance",
        knowledge_cutoff=datetime(2026, 8, 28, 18, tzinfo=UTC),
    )

    assert result["status"] == "OK"
    assert result["source"] == "approved-project-knowledge"
    assert result["count"] == 1
    hit = result["hits"][0]
    assert hit["document_id"] == "evidence-contract"
    assert hit["provenance"] == "KNOWLEDGE"
    assert len(hit["content_digest"]) == 64


def test_catalog_excludes_entries_not_valid_at_historical_cutoff():
    result = KnowledgeCatalog().search(
        "Agent 工具",
        knowledge_cutoff=datetime(2026, 8, 28, 15, tzinfo=UTC),
    )

    assert result["status"] == "EMPTY"
    assert result["hits"] == []


def test_catalog_rejects_future_cutoff_and_empty_query():
    with pytest.raises(ValueError, match="knowledge_cutoff_in_future"):
        KnowledgeCatalog().search(
            "模型",
            knowledge_cutoff=datetime(2099, 1, 1, tzinfo=UTC),
        )
    with pytest.raises(ValueError, match="knowledge_query_invalid"):
        KnowledgeCatalog().search("   ")


def test_knowledge_entry_rejects_tampered_content_digest():
    with pytest.raises(ValueError, match="knowledge_content_digest_mismatch"):
        KnowledgeEntry(
            document_id="tampered-entry",
            revision="2026-08-29",
            title="测试",
            content="内容",
            tags=("测试",),
            scopes=frozenset({"agent.chat"}),
            valid_from=datetime(2026, 8, 28, tzinfo=UTC),
            content_digest="0" * 64,
        )


@pytest.mark.asyncio
async def test_search_knowledge_tool_is_registered_without_market_evidence_status():
    registry = ToolRegistry()
    observation = await registry.dispatch("search_knowledge", {"query": "Flink CEP"})

    assert observation.success is True
    assert observation.result["hits"][0]["document_id"] == "stream-processing"
    assert "search_knowledge" not in AgentOrchestrator.PROJECT_EVIDENCE_ACTIONS
    assert len(APPROVED_KNOWLEDGE) == 4
