package com.crypto.api.service;

import com.crypto.api.dto.BacktestResult;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 临时回测运行结果存储（后续可替换为数据库持久化）
 */
@Component
public class BacktestRunStore {

    private final Map<String, BacktestResult> runs = new ConcurrentHashMap<>();

    public void put(String runId, BacktestResult result) {
        runs.put(runId, result);
    }

    public BacktestResult get(String runId) {
        return runs.get(runId);
    }
}
