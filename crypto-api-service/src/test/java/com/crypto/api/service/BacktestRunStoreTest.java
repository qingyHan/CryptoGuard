package com.crypto.api.service;

import com.crypto.api.dto.BacktestResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class BacktestRunStoreTest {

    private BacktestRunStore store;

    @BeforeEach
    void setUp() {
        store = new BacktestRunStore();
    }

    @Test
    void putAndGet_returnsStoredResult() {
        BacktestResult result = BacktestResult.builder().strategyName("SMA").totalReturn(10.5).build();
        store.put("run-1", result);

        BacktestResult retrieved = store.get("run-1");
        assertNotNull(retrieved);
        assertEquals("SMA", retrieved.getStrategyName());
        assertEquals(10.5, retrieved.getTotalReturn());
    }

    @Test
    void get_nonExistentKey_returnsNull() {
        assertNull(store.get("does-not-exist"));
    }

    @Test
    void get_expiredEntry_returnsNull() throws Exception {
        BacktestResult result = BacktestResult.builder().strategyName("Expired").build();
        store.put("run-expired", result);

        // Use reflection to set the entry's createdAt to 2 hours ago
        forceEntryAge("run-expired", 2 * 3600_000L);

        assertNull(store.get("run-expired"));
    }

    @Test
    void evictExpired_removesOnlyExpiredEntries() throws Exception {
        store.put("fresh", BacktestResult.builder().strategyName("Fresh").build());
        store.put("old", BacktestResult.builder().strategyName("Old").build());

        forceEntryAge("old", 2 * 3600_000L);

        store.evictExpired();

        assertNotNull(store.get("fresh"));
        assertNull(store.get("old"));
    }

    @Test
    void put_beyondMaxEntries_evictsAndInserts() {
        // Fill to capacity (200)
        for (int i = 0; i < 200; i++) {
            store.put("fill-" + i, BacktestResult.builder().strategyName("S" + i).build());
        }

        // 201st entry should succeed (evicts one to make room)
        store.put("overflow", BacktestResult.builder().strategyName("Overflow").build());
        assertNotNull(store.get("overflow"));
    }

    @Test
    void multiplePutSameKey_overwritesPrevious() {
        store.put("k", BacktestResult.builder().strategyName("baseline").build());
        store.put("k", BacktestResult.builder().strategyName("candidate").build());

        assertEquals("candidate", store.get("k").getStrategyName());
    }

    /**
     * 通过反射修改 entry 的 createdAt 时间来模拟过期
     */
    private void forceEntryAge(String runId, long ageMs) throws Exception {
        Field runsField = BacktestRunStore.class.getDeclaredField("runs");
        runsField.setAccessible(true);
        Map<?, ?> runs = (Map<?, ?>) runsField.get(store);

        Object entry = runs.get(runId);
        assertNotNull(entry, "Entry not found for runId: " + runId);

        // Entry is a record, need to create new one with adjusted time
        // Get the result field
        Field resultField = entry.getClass().getDeclaredField("result");
        resultField.setAccessible(true);
        Object result = resultField.get(entry);

        // Create new entry with old createdAt
        var constructor = entry.getClass().getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        Object newEntry = constructor.newInstance(result, Instant.now().toEpochMilli() - ageMs);
        Map.class.getMethod("put", Object.class, Object.class).invoke(runs, runId, newEntry);
    }
}
