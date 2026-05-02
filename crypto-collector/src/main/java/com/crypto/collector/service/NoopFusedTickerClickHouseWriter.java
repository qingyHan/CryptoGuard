package com.crypto.collector.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnMissingBean(FusedTickerClickHouseWriter.class)
public class NoopFusedTickerClickHouseWriter implements FusedTickerClickHouseWriter {

    @Override
    public void write(FusedTickerSnapshot snapshot) {
        // ClickHouse fused ticker persistence is optional for local runtimes.
    }
}
