package com.crypto.api.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaperTradingRealtimeFeedRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    private String interval;
    private String signal;
    private String signalSource;
    private String signalLabel;
}
