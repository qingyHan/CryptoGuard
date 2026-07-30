import logging
import re

from crypto_cognition_sidecar.api.contracts import WhyResponse
from crypto_cognition_sidecar.observability.metrics import record_agent_citation_lint_rejection

logger = logging.getLogger("why_engine.linter")

CITATION_PATTERN = re.compile(r"\[([a-zA-Z0-9_\-]+)\]")


def has_nested_or_unbalanced_brackets(text: str | None) -> bool:
    if not text:
        return False
    depth = 0
    for char in text:
        if char == "[":
            depth += 1
            if depth > 1:
                return True
        elif char == "]":
            depth -= 1
            if depth < 0:
                return True
    return depth != 0


def extract_citations(text: str) -> list[str]:
    return CITATION_PATTERN.findall(text)


class CitationLinter:
    def verify(self, response: WhyResponse, valid_node_ids: set[str]) -> bool:
        ok = self._verify(response, valid_node_ids)
        if not ok:
            record_agent_citation_lint_rejection()
        return ok

    def _verify(self, response: WhyResponse, valid_node_ids: set[str]) -> bool:
        if not response:
            logger.warning("Linter 校验失败：WhyResponse 实体为 None")
            return False

        logger.debug(f"开始执行引用校验，图谱有效节点集: {valid_node_ids}")

        # 1. 校验核心摘要 (Summary)
        summary = response.summary
        if not summary or not summary.strip():
            logger.warning("Linter 校验失败：Summary 为空")
            return False

        if has_nested_or_unbalanced_brackets(summary):
            logger.warning(f'Linter 校验失败：Summary 包含嵌套或不平衡的括号: "{summary}"')
            return False

        # 使用中文与英文常见句号、换行对摘要进行分句校验
        sentences = re.split(r"[。！？\n\r]+", summary)
        for sentence in sentences:
            trimmed = sentence.strip()
            if not trimmed:
                continue

            citations = extract_citations(trimmed)
            if not citations:
                logger.warning(f'Linter 校验失败：摘要中的句子缺失引用: "{trimmed}"')
                return False

            for node_id in citations:
                if node_id not in valid_node_ids:
                    logger.warning(
                        f'Linter 校验失败：摘要中句子引用了不存在的虚假节点 [{node_id}]: "{trimmed}"'
                    )
                    return False

        # 2. 校验正向驱动因素 (Drivers)
        drivers = response.drivers
        if not drivers:
            logger.warning("Linter 校验失败：Drivers 列表为空")
            return False

        for driver in drivers:
            claim = driver.claim
            if not claim or not claim.strip():
                logger.warning("Linter 校验失败：Driver 中的 claim 为空")
                return False

            if has_nested_or_unbalanced_brackets(claim):
                logger.warning(
                    f'Linter 校验失败：Driver 中的 claim 包含嵌套或不平衡的括号: "{claim}"'
                )
                return False

            claim_citations = extract_citations(claim)
            if not claim_citations:
                logger.warning(f'Linter 校验失败：Driver 主张缺失引用: "{claim}"')
                return False

            for node_id in claim_citations:
                if node_id not in valid_node_ids:
                    logger.warning(
                        f'Linter 校验失败：Driver 主张引用了虚假节点 [{node_id}]: "{claim}"'
                    )
                    return False

            evidence_ids = driver.evidence_ids
            if not evidence_ids:
                logger.warning("Linter 校验失败：Driver 中的 evidence_ids 列表为空")
                return False

            for node_id in evidence_ids:
                if node_id not in valid_node_ids:
                    logger.warning(
                        f"Linter 校验失败：Driver 中的 evidence_ids 包含非法节点 ID [{node_id}]"
                    )
                    return False

        # 3. 校验反面/冲突证据因素 (CounterEvidence) - 如果存在
        counter_evidences = response.counter_evidence
        if counter_evidences:
            for ce in counter_evidences:
                claim = ce.claim
                if not claim or not claim.strip():
                    logger.warning("Linter 校验失败：CounterEvidence 中的 claim 为空")
                    return False

                if has_nested_or_unbalanced_brackets(claim):
                    logger.warning(
                        f'Linter 校验失败：CounterEvidence 中的 claim 包含嵌套或不平衡的括号: "{claim}"'
                    )
                    return False

                ce_citations = extract_citations(claim)
                if not ce_citations:
                    logger.warning(f'Linter 校验失败：CounterEvidence 主张缺失引用: "{claim}"')
                    return False

                for node_id in ce_citations:
                    if node_id not in valid_node_ids:
                        logger.warning(
                            f'Linter 校验失败：CounterEvidence 主张引用了虚假节点 [{node_id}]: "{claim}"'
                        )
                        return False

                evidence_ids = ce.evidence_ids
                if not evidence_ids:
                    logger.warning("Linter 校验失败：CounterEvidence 中的 evidence_ids 列表为空")
                    return False

                for node_id in evidence_ids:
                    if node_id not in valid_node_ids:
                        logger.warning(
                            f"Linter 校验失败：CounterEvidence 中的 evidence_ids 包含非法节点 ID [{node_id}]"
                        )
                        return False

        # 4. 校验相似类比案例 (Analogies) - 如果存在
        analogies = response.analogies
        if analogies:
            for analogy in analogies:
                case_id = analogy.case_id
                if not case_id or not case_id.strip():
                    logger.warning("Linter 校验失败：Analogy 中的 case_id 为空")
                    return False

                if case_id not in valid_node_ids:
                    logger.warning(
                        f"Linter 校验失败：Analogy 引用了虚假的历史案例节点 ID [{case_id}]"
                    )
                    return False

        logger.debug("大模型因果分析引用校验成功通过！")
        return True
