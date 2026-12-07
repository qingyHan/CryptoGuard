package com.crypto.common.monitoring;

import com.crypto.common.constants.RedisKeys;

/**
 * 将生产端活动原子写入 Redis。计数从键创建时开始累计，
 * 时间戳和生产者标识记录所有写入方中最近一次观测。
 */
public final class KafkaTopicObservation {

    public static final String COUNT = "count";
    public static final String LAST_ACTIVITY_AT = "lastActivityAt";
    public static final String PRODUCER = "producer";
    public static final String SERIES = "series";
    public static final int HISTORY_WINDOW_SECONDS = 60;
    private static final int HISTORY_SLOT_COUNT = 300;
    private static final String HISTORY_FIELD_PREFIX = "h:";

    /**
     * KEYS[1] 为主题哈希。ARGV 包含正计数增量、毫秒观测时间、生产者
     * 和本次写入的 UUID。仅创建哈希时将该 UUID 保留为序列标识。
     * 可选参数按写入方实际观测的 UTC 秒分配批次计数。
     */
    public static final String UPDATE_SCRIPT = """
            local observedAt = tonumber(ARGV[2])
            local delta = tonumber(ARGV[1])
            if not delta or delta < 1 or not observedAt or observedAt < 1
                    or not ARGV[3] or ARGV[3] == '' or not ARGV[4] or ARGV[4] == '' then
                return redis.error_reply('invalid topic observation')
            end
            local updates = {}
            if #ARGV > 4 then
                if (#ARGV - 4) % 2 ~= 0 then
                    return redis.error_reply('invalid observation buckets')
                end
                local now = tonumber(redis.call('TIME')[1])
                local total = 0
                local previous = 0
                for i = 5, #ARGV, 2 do
                    local second = tonumber(ARGV[i])
                    local count = tonumber(ARGV[i + 1])
                    if not second or second <= previous or second ~= math.floor(second)
                            or second > math.floor(observedAt / 1000) or not count or count < 1
                            or count ~= math.floor(count) then
                        return redis.error_reply('invalid observation bucket')
                    end
                    previous = second
                    total = total + count
                    if second > now - $SLOT_COUNT and second <= now then
                        local field = '$HISTORY_FIELD' .. (second % $SLOT_COUNT)
                        local stored = redis.call('HGET', KEYS[1], field)
                        local oldSecond, oldCount = string.match(stored or '', '^(%d+):(%d+)$')
                        oldSecond = tonumber(oldSecond)
                        if not oldSecond or oldSecond <= second or oldSecond > now then
                            if oldSecond == second then
                                count = count + tonumber(oldCount)
                            end
                            if count >= 9007199254740992 then
                                return redis.error_reply('observation bucket count overflow')
                            end
                            updates[field] = string.format('%.0f:%.0f', second, count)
                        end
                    end
                end
                if total ~= delta then
                    return redis.error_reply('observation buckets do not match the batch count')
                end
            end
            local lastActivity = tonumber(redis.call('HGET', KEYS[1], '$LAST_ACTIVITY_AT'))
            redis.call('HINCRBY', KEYS[1], '$COUNT', ARGV[1])
            redis.call('HSETNX', KEYS[1], '$SERIES', ARGV[4])
            if not lastActivity or observedAt >= lastActivity then
                redis.call('HSET', KEYS[1], '$LAST_ACTIVITY_AT', ARGV[2], '$PRODUCER', ARGV[3])
            end
            for field, value in pairs(updates) do
                redis.call('HSET', KEYS[1], field, value)
            end
            return 1
            """.replace("$LAST_ACTIVITY_AT", LAST_ACTIVITY_AT)
            .replace("$COUNT", COUNT)
            .replace("$SERIES", SERIES)
            .replace("$PRODUCER", PRODUCER)
            .replace("$HISTORY_FIELD", HISTORY_FIELD_PREFIX)
            .replace("$SLOT_COUNT", Integer.toString(HISTORY_SLOT_COUNT));

    private KafkaTopicObservation() {
    }

    public static String key(String topic) {
        return RedisKeys.buildKafkaTopicObservationKey(topic);
    }

    public static String historyField(long epochSecond) {
        return HISTORY_FIELD_PREFIX + Math.floorMod(epochSecond, HISTORY_SLOT_COUNT);
    }

    /** 仅当槽位仍对应指定秒时返回已存储计数。 */
    public static Long historyCount(long epochSecond, String value) {
        String prefix = epochSecond + ":";
        if (value == null || !value.startsWith(prefix)) {
            return null;
        }
        try {
            long count = Long.parseLong(value, prefix.length(), value.length(), 10);
            return count > 0L ? count : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
