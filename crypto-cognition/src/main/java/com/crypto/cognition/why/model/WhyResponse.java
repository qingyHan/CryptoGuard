package com.crypto.cognition.why.model;

import com.crypto.cognition.evidence.model.EvidenceNode;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonAlias;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/** 认知层因果叙事返回实体，包含证据引用和实际执行路径。 */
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

    /** Java 收集器拥有的查询状态，不代表来源质量或结论支持程度。 */
    @JsonProperty("collection_status")
    @JsonAlias("collectionStatus")
    private java.util.Map<String, String> collectionStatus;

    /** 实际生成结果的模型标识；确定性降级时为固定模板标识。 */
    private String model;

    /** 服务端实际执行路径，不能由模型输入覆盖。已由信封 {@code source} 取代（FR-37），保留一个版本。 */
    @JsonProperty("execution_path")
    @JsonAlias("executionPath")
    private String executionPath;

    /** 发生确定性降级时的稳定原因码或安全摘要；正常路径为空。已由信封 {@code fallbackReason} 取代（FR-37），保留一个版本。 */
    @JsonProperty("degraded_reason")
    @JsonAlias("degradedReason")
    private String degradedReason;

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

        /** 该历史案例发生后 30 分钟的资产实际收益率；尚未成熟时为空。 */
        @JsonProperty("post_outcome_pct")
        @JsonAlias("postOutcomePct")
        private Double postOutcomePct;

        /** outcome 的成熟状态，避免把缺失收益误解为 0。 */
        @JsonProperty("outcome_status")
        @JsonAlias("outcomeStatus")
        private String outcomeStatus;

        /** 当前事件与该历史案例的归一化相似度分值，取值范围 [0, 1]。 */
        private double similarity;
    }
}
