package com.crypto.api.dto.cognition;

import lombok.Data;

import java.util.List;

@Data
public class DqDiagnoseRequest {
    private String symbol;
    private String source;
    private long eventTime;
    private int totalCount;
    private int clockSkewCount;
    private int latencySpikeCount;
    private int seqGapCount;
    private int lowDqScoreCount;
    private int invalidPayloadCount;
    private int unknownReasonCount;
    private double avgDqScore;
    private List<String> reasonCodes;
    private List<String> reasonDetails;

    public List<String> getReasonCodes() {
        return reasonCodes == null ? null : List.copyOf(reasonCodes);
    }

    public void setReasonCodes(List<String> reasonCodes) {
        this.reasonCodes = reasonCodes == null ? null : List.copyOf(reasonCodes);
    }

    public List<String> getReasonDetails() {
        return reasonDetails == null ? null : List.copyOf(reasonDetails);
    }

    public void setReasonDetails(List<String> reasonDetails) {
        this.reasonDetails = reasonDetails == null ? null : List.copyOf(reasonDetails);
    }
}
