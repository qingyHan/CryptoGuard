package com.crypto.api.service.support;

import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Redis 监控分桶的有界扫描工具。
 *
 * <p>监控 key 由多个 Flink subtask 动态产生，不能预先枚举；统一使用 SCAN，禁止在请求链路调用 KEYS。
 * 返回值保留 key 与批量读取值的对应关系，并通过上限避免异常 key 数量放大请求成本。</p>
 */
public final class RedisScanSupport {

    private RedisScanSupport() {
        throw new UnsupportedOperationException("工具类不可实例化");
    }

    public static Map<String, String> scanValues(
            StringRedisTemplate redisTemplate,
            String pattern,
            int limit) {
        int safeLimit = Math.max(1, limit);
        List<String> keys = new ArrayList<>();
        ScanOptions options = ScanOptions.scanOptions().match(pattern).count(256).build();
        try (Cursor<String> cursor = redisTemplate.scan(options)) {
            if (cursor == null) {
                return Map.of();
            }
            while (cursor.hasNext() && keys.size() < safeLimit) {
                keys.add(cursor.next());
            }
        }
        if (keys.isEmpty()) {
            return Map.of();
        }

        List<String> values = redisTemplate.opsForValue().multiGet(keys);
        Map<String, String> result = new LinkedHashMap<>();
        for (int index = 0; index < keys.size(); index++) {
            String value = values != null && index < values.size() ? values.get(index) : null;
            result.put(keys.get(index), value);
        }
        return result;
    }
}
