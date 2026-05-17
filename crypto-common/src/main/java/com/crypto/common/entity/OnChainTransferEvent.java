package com.crypto.common.entity;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Normalized on-chain transfer event used by the on-chain intelligence pipeline.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OnChainTransferEvent implements Serializable {

    private static final long serialVersionUID = 1L;

    private String chain;
    private String txHash;
    private Integer logIndex;
    private String asset;
    private String stdSymbol;
    private String fromAddress;
    private String toAddress;
    private String fromLabel;
    private String toLabel;
    private String direction;
    private BigDecimal amount;
    private BigDecimal amountUsd;
    private BigDecimal confidence;
    private String source;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "UTC")
    private LocalDateTime blockTime;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "UTC")
    private LocalDateTime ingestTime;

    private String rawJson;
}
