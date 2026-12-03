package com.crypto.api.dto.cognition;

import com.crypto.cognition.evidence.model.EvidenceNode;
import com.crypto.cognition.why.model.WhyResponse;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.Map;

/** 公开 Why 响应内容，执行来源和降级原因由外层响应承载。 */
@Schema(name = "WhyResponse")
public record WhyAnalysisView(
        String summary,
        List<WhyResponse.Driver> drivers,
        @JsonProperty("counter_evidence") List<WhyResponse.CounterEvidence> counterEvidence,
        List<WhyResponse.Analogy> analogies,
        List<EvidenceNode> nodes,
        @JsonProperty("collection_status") Map<String, String> collectionStatus,
        String model,
        @JsonProperty("tokens_in") int tokensIn,
        @JsonProperty("tokens_out") int tokensOut,
        @JsonProperty("latency_ms") long latencyMs,
        @JsonProperty("correlation_id") String correlationId) {

    public static WhyAnalysisView from(WhyResponse report) {
        return new WhyAnalysisView(report.getSummary(), report.getDrivers(), report.getCounterEvidence(),
                report.getAnalogies(), report.getNodes(), report.getCollectionStatus(), report.getModel(),
                report.getTokensIn(), report.getTokensOut(), report.getLatencyMs(), report.getCorrelationId());
    }
}
