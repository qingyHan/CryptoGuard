package com.crypto.cognition.why.model;

import com.crypto.cognition.evidence.model.EvidenceNode;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonAlias;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 认知层因果叙事返回实体。
 * <p>
 * 整合了大模型生成的结构化结论，包含摘要、关键驱动因素、反面证据和历史类比。
 * 字段映射支持标准 camelCase 与 JSON 序列化的 snake_case。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WhyResponse {

    /** 核心分析执行摘要，总结事件发生的主导原因。每一句话必须含有一个有效引用 */
    private String summary;

    /** 关键正向驱动因素列表 */
    private List<Driver> drivers;

    /** 反面或冲突证据因子列表 */
    @JsonProperty("counter_evidence")
    @JsonAlias("counterEvidence")
    private List<CounterEvidence> counterEvidence;

    /** 历史相似类比案例列表 */
    private List<Analogy> analogies;

    /** 本次追因相关的证据图节点快照，供前端渲染节点及迷你图表 */
    private List<EvidenceNode> nodes;

    /** 执行本次推理的大语言模型 ID */
    private String model;

    /** 本次请求消耗的 Input Tokens 数 */
    @JsonProperty("tokens_in")
    @JsonAlias("tokensIn")
    private int tokensIn;

    /** 本次请求消耗的 Output Tokens 数 */
    @JsonProperty("tokens_out")
    @JsonAlias("tokensOut")
    private int tokensOut;

    /** 本次 LLM 端到端调用的网络与推理延迟（单位：毫秒） */
    @JsonProperty("latency_ms")
    @JsonAlias("latencyMs")
    private long latencyMs;

    /** 本次因果分析的全局唯一追踪关联 ID */
    @JsonProperty("correlation_id")
    @JsonAlias("correlationId")
    private String correlationId;

    /**
     * 正向驱动因素。
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Driver {
        /** 驱动主张描述。句子必须含有一个或多个 [node_id] 引用 */
        private String claim;

        /** 与该主张直接关联并提供支撑的证据图节点 ID 列表 */
        @JsonProperty("evidence_ids")
        @JsonAlias("evidenceIds")
        private List<String> evidenceIds;

        /** 该主张的置信度分值，取值范围 [0, 1] */
        private double confidence;
    }

    /**
     * 反面/冲突证据因素。
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CounterEvidence {
        /** 冲突性主张描述。句子必须含有一个或多个 [node_id] 引用 */
        private String claim;

        /** 与该主张直接关联的证据图节点 ID 列表 */
        @JsonProperty("evidence_ids")
        @JsonAlias("evidenceIds")
        private List<String> evidenceIds;
    }

    /**
     * 历史案例类比因子。
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Analogy {
        /** 召回的历史相似案例 ID (对应证据图节点 ID) */
        @JsonProperty("case_id")
        @JsonAlias("caseId")
        private String caseId;

        /** 该历史案例发生后 30 分钟的资产实际收益率 */
        @JsonProperty("post_outcome_pct")
        @JsonAlias("postOutcomePct")
        private double postOutcomePct;

        /** 当前事件特征向量与该相似案例的余弦相似度分值，取值范围 [0, 1] */
        private double similarity;
    }
}
