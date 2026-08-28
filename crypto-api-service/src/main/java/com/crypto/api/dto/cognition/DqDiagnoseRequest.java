package com.crypto.api.dto.cognition;

import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.AssertTrue;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

import java.util.List;

@Data
public class DqDiagnoseRequest {
    @Size(max = 64)
    private String symbol;
    @Size(max = 64)
    private String source;
    @Min(100_000_000_000L)
    private long eventTime;
    @Min(0)
    private int totalCount;
    @Min(0)
    private int clockSkewCount;
    @Min(0)
    private int latencySpikeCount;
    @Min(0)
    private int seqGapCount;
    @Min(0)
    private int lowDqScoreCount;
    @Min(0)
    private int invalidPayloadCount;
    @Min(0)
    private int unknownReasonCount;
    @DecimalMin("0.0")
    @DecimalMax("1.0")
    private double avgDqScore;
    @Size(max = 100)
    private List<@Size(max = 128) String> reasonCodes;
    @Size(max = 100)
    private List<@Size(max = 512) String> reasonDetails;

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

    @AssertTrue(message = "diagnostic reason counts must not exceed totalCount")
    @JsonIgnore
    public boolean isReasonCountsValid() {
        long classified = (long) clockSkewCount
                + latencySpikeCount
                + seqGapCount
                + lowDqScoreCount
                + invalidPayloadCount
                + unknownReasonCount;
        return classified <= totalCount;
    }
}
