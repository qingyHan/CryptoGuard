package com.crypto.flink.sink;

import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;

/** Flink Redis sink 统一连接工厂，确保启用 Redis AUTH 时所有 sink 使用同一契约。 */
public final class RedisPoolFactory {

    private RedisPoolFactory() {
    }

    public static JedisPool create(JedisPoolConfig config, String host, int port, int timeoutMs) {
        String password = System.getenv("REDIS_PASSWORD");
        if (password == null || password.isBlank()) {
            return new JedisPool(config, host, port, timeoutMs);
        }
        return new JedisPool(config, host, port, timeoutMs, password);
    }
}
