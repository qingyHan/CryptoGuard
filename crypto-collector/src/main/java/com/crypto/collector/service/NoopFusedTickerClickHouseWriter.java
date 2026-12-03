package com.crypto.collector.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(prefix = "collector.fusion.clickhouse", name = "enabled",
        havingValue = "false", matchIfMissing = true)
public class NoopFusedTickerClickHouseWriter implements FusedTickerClickHouseWriter {

    @Override
    public void write(FusedTickerSnapshot snapshot) {
        // ClickHouse fused ticker persistence is optional for local runtimes.
    }
}
