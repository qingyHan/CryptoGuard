package com.crypto.api.dto.cognition;

import lombok.Data;

@Data
public class DqDiagnoseResponse {
    private String cause;
    private float confidence;
    private String suggestedAction;
    private String reason;
}
