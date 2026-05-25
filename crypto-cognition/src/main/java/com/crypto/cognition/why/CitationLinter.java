package com.crypto.cognition.why;

import com.crypto.cognition.evidence.model.EvidenceGraph;
import com.crypto.cognition.why.model.WhyResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 引用检查器 (Citation Linter)。
 * <p>
 * 实现极度严格的引用校验机制，确保：
 * <ol>
 *   <li>Summary 里的每一句独立句子必须含有一个或多个 {@code [node_id]} 格式的引用。</li>
 *   <li>Drivers 与 CounterEvidence 的每一条 claim 也必须含有引用。</li>
 *   <li>所有被引用的 node_id 必须在本次生成的证据图谱中实际合法存在。</li>
 *   <li>没有虚构引用、没有引用缺失。</li>
 * </ol>
 * 只要有任意一项违反，整个校验立即判定失败，从而触发本地降级。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 * @see WhyResponse
 * @see EvidenceGraph
 */
@Slf4j
@Component
public class CitationLinter {

    /** 匹配引用标识的正则，如 [node_id_123] */
    private static final Pattern CITATION_PATTERN = Pattern.compile("\\[([a-zA-Z0-9_\\-]+)\\]");

    /**
     * 对大模型返回的因果分析进行引用完整性强校验。
     *
     * @param response 大模型解析后的 WhyResponse 实体
     * @param graph    本轮构建出的真实证据图谱
     * @return 校验通过返回 true；有任意违规或缺失返回 false
     */
    public boolean verify(WhyResponse response, EvidenceGraph graph) {
        if (response == null) {
            log.warn("Linter 校验失败：WhyResponse 实体为 null");
            return false;
        }
        if (graph == null) {
            log.warn("Linter 校验失败：EvidenceGraph 实体为 null");
            return false;
        }

        Set<String> validNodeIds = graph.allNodeIds();
        log.debug("开始执行引用校验，图谱有效节点集: {}", validNodeIds);

        // 1. 校验核心摘要 (Summary)
        String summary = response.getSummary();
        if (summary == null || summary.isBlank()) {
            log.warn("Linter 校验失败：Summary 为空");
            return false;
        }

        if (hasNestedOrUnbalancedBrackets(summary)) {
            log.warn("Linter 校验失败：Summary 包含嵌套或不平衡的括号: \"{}\"", summary);
            return false;
        }

        // 使用中文与英文常见句号、换行对摘要进行分句校验
        String[] sentences = summary.split("[。！？\\n\\r]+");
        for (String sentence : sentences) {
            String trimmed = sentence.trim();
            if (trimmed.isEmpty()) {
                continue;
            }

            List<String> citations = extractCitations(trimmed);
            if (citations.isEmpty()) {
                log.warn("Linter 校验失败：摘要中的句子缺失引用: \"{}\"", trimmed);
                return false;
            }

            for (String nodeId : citations) {
                if (!validNodeIds.contains(nodeId)) {
                    log.warn("Linter 校验失败：摘要中句子引用了不存在的虚假节点 [{}]: \"{}\"", nodeId, trimmed);
                    return false;
                }
            }
        }

        // 2. 校验正向驱动因素 (Drivers)
        List<WhyResponse.Driver> drivers = response.getDrivers();
        if (drivers == null || drivers.isEmpty()) {
            log.warn("Linter 校验失败：Drivers 列表为空");
            return false;
        }

        for (WhyResponse.Driver driver : drivers) {
            String claim = driver.getClaim();
            if (claim == null || claim.isBlank()) {
                log.warn("Linter 校验失败：Driver 中的 claim 为空");
                return false;
            }

            if (hasNestedOrUnbalancedBrackets(claim)) {
                log.warn("Linter 校验失败：Driver 中的 claim 包含嵌套或不平衡的括号: \"{}\"", claim);
                return false;
            }

            List<String> claimCitations = extractCitations(claim);
            if (claimCitations.isEmpty()) {
                log.warn("Linter 校验失败：Driver 主张缺失引用: \"{}\"", claim);
                return false;
            }

            for (String nodeId : claimCitations) {
                if (!validNodeIds.contains(nodeId)) {
                    log.warn("Linter 校验失败：Driver 主张引用了虚假节点 [{}]: \"{}\"", nodeId, claim);
                    return false;
                }
            }

            List<String> evidenceIds = driver.getEvidenceIds();
            if (evidenceIds == null || evidenceIds.isEmpty()) {
                log.warn("Linter 校验失败：Driver 中的 evidence_ids 列表为空");
                return false;
            }

            for (String nodeId : evidenceIds) {
                if (!validNodeIds.contains(nodeId)) {
                    log.warn("Linter 校验失败：Driver 中的 evidence_ids 包含非法节点 ID [{}]", nodeId);
                    return false;
                }
            }
        }

        // 3. 校验反面/冲突证据因素 (CounterEvidence) - 如果存在
        List<WhyResponse.CounterEvidence> counterEvidences = response.getCounterEvidence();
        if (counterEvidences != null) {
            for (WhyResponse.CounterEvidence ce : counterEvidences) {
                String claim = ce.getClaim();
                if (claim == null || claim.isBlank()) {
                    log.warn("Linter 校验失败：CounterEvidence 中的 claim 为空");
                    return false;
                }

                if (hasNestedOrUnbalancedBrackets(claim)) {
                    log.warn("Linter 校验失败：CounterEvidence 中的 claim 包含嵌套或不平衡的括号: \"{}\"", claim);
                    return false;
                }

                List<String> ceCitations = extractCitations(claim);
                if (ceCitations.isEmpty()) {
                    log.warn("Linter 校验失败：CounterEvidence 主张缺失引用: \"{}\"", claim);
                    return false;
                }

                for (String nodeId : ceCitations) {
                    if (!validNodeIds.contains(nodeId)) {
                        log.warn("Linter 校验失败：CounterEvidence 主张引用了虚假节点 [{}]: \"{}\"", nodeId, claim);
                        return false;
                    }
                }

                List<String> evidenceIds = ce.getEvidenceIds();
                if (evidenceIds == null || evidenceIds.isEmpty()) {
                    log.warn("Linter 校验失败：CounterEvidence 中的 evidence_ids 列表为空");
                    return false;
                }

                for (String nodeId : evidenceIds) {
                    if (!validNodeIds.contains(nodeId)) {
                        log.warn("Linter 校验失败：CounterEvidence 中的 evidence_ids 包含非法节点 ID [{}]", nodeId);
                        return false;
                    }
                }
            }
        }

        // 4. 校验相似类比案例 (Analogies) - 如果存在
        List<WhyResponse.Analogy> analogies = response.getAnalogies();
        if (analogies != null) {
            for (WhyResponse.Analogy analogy : analogies) {
                String caseId = analogy.getCaseId();
                if (caseId == null || caseId.isBlank()) {
                    log.warn("Linter 校验失败：Analogy 中的 case_id 为空");
                    return false;
                }

                if (!validNodeIds.contains(caseId)) {
                    log.warn("Linter 校验失败：Analogy 引用了虚假的历史案例节点 ID [{}]", caseId);
                    return false;
                }
            }
        }

        log.debug("大模型因果分析引用校验成功通过！");
        return true;
    }

    /**
     * 检查文本是否包含嵌套的括号（形如 `[a [b] c]`）或者不平衡的括号。
     *
     * @param text 输入文本
     * @return 如果存在嵌套或不平衡的括号返回 true，否则返回 false
     */
    private boolean hasNestedOrUnbalancedBrackets(String text) {
        if (text == null) {
            return false;
        }
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '[') {
                depth++;
                if (depth > 1) {
                    return true;
                }
            } else if (c == ']') {
                depth--;
                if (depth < 0) {
                    return true;
                }
            }
        }
        return depth != 0;
    }

    /**
     * 从单条文本中提取出所有形如 [node_id] 的节点 ID 列表。
     */
    private List<String> extractCitations(String text) {
        List<String> citations = new ArrayList<>();
        Matcher matcher = CITATION_PATTERN.matcher(text);
        while (matcher.find()) {
            citations.add(matcher.group(1));
        }
        return citations;
    }
}
