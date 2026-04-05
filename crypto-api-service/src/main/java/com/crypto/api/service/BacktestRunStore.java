package com.crypto.api.service;

import com.crypto.api.dto.BacktestResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 回测运行结果内存缓存（LRU + TTL 双重驱逐）
 *
 * <p>
 * 使用 access-order {@link LinkedHashMap} 实现严格 LRU 语义：
 * 当缓存容量达到 {@code MAX_ENTRIES} 时，自动移除最近最少访问的条目，
 * 而非原有 {@code ConcurrentHashMap.findFirst()} 的随机驱逐。
 * </p>
 *
 * <p>
 * 并发安全：所有写操作通过 {@code synchronized} 块保护，
 * 读操作需占用 map 锁（LinkedHashMap access-order 需要写锁以更新链表指针）。
 * 预期并发量很低（回测提交不频繁），此设计已足够。
 * </p>
 *
 * <p>每条结果最多保留 {@code TTL_MS}（1 小时），最多保留 {@code MAX_ENTRIES} 条。</p>
 */
@Slf4j
@Component
public class BacktestRunStore {

    private static final int MAX_ENTRIES = 200;
    private static final long TTL_MS = 3600_000L; // 1 hour

    /**
     * access-order LinkedHashMap + synchronized wrapper.
     * removeEldestEntry ensures capacity-based LRU eviction kicks in on every put.
     */
    @SuppressWarnings("java:S2160") // overriding removeEldestEntry is safe here
    private final Map<String, Entry> runs = Collections.synchronizedMap(
            new LinkedHashMap<>(MAX_ENTRIES + 1, 0.75f, true /* access-order = LRU */) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Entry> eldest) {
                    return size() > MAX_ENTRIES;
                }
            }
    );

    public void put(String runId, BacktestResult result) {
        runs.put(runId, new Entry(result, Instant.now().toEpochMilli()));
        log.debug("BacktestRunStore: put runId={}, size={}", runId, runs.size());
    }

    public BacktestResult get(String runId) {
        synchronized (runs) {
            Entry entry = runs.get(runId); // also updates access order
            if (entry == null) {
                return null;
            }
            if (isExpired(entry)) {
                runs.remove(runId);
                return null;
            }
            return entry.result;
        }
    }

    /** 每 10 分钟清理过期条目 */
    @Scheduled(fixedRate = 600_000)
    public void evictExpired() {
        int before = runs.size();
        synchronized (runs) {
            Iterator<Map.Entry<String, Entry>> it = runs.entrySet().iterator();
            while (it.hasNext()) {
                if (isExpired(it.next().getValue())) {
                    it.remove();
                }
            }
        }
        int evicted = before - runs.size();
        if (evicted > 0) {
            log.debug("BacktestRunStore: evicted {} expired entries, remaining {}", evicted, runs.size());
        }
    }

    private boolean isExpired(Entry entry) {
        return Instant.now().toEpochMilli() - entry.createdAt > TTL_MS;
    }

    private record Entry(BacktestResult result, long createdAt) {}
}
