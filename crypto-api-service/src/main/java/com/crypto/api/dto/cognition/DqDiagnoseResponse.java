package com.crypto.api.dto.cognition;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

@Data
public class DqDiagnoseResponse {
    private String cause;
    private float confidence;
    private String suggestedAction;
    private String reason;
    @JsonProperty("executionPath")
    @JsonAlias("execution_path")
    private String executionPath;
    @JsonProperty("degradedReason")
    @JsonAlias("degraded_reason")
    private String degradedReason;
}
