package com.crypto.common.monitoring;

import java.util.List;

/** 对同一批具有合格报价基准的成交累加事件数和离群数。 */
public record DqOutlierObservation(long total, long outliers) {
    public static final String KEY = "monitor:dq:outlier-observation:v2";
    public static final List<Object> FIELDS = List.of("total", "outliers");

    public static final String UPDATE_SCRIPT = """
            local maxCount = '9223372036854775807'
            local function greater(left, right)
                return #left > #right or (#left == #right and left > right)
            end
            local function validCount(value)
                return type(value) == 'string'
                    and (value == '0' or string.match(value, '^[1-9][0-9]*$'))
                    and not greater(value, maxCount)
            end
            -- 以字符串递增保留 Lua 浮点整数范围之外的精度，两项计数一次提交。
            local function increment(value)
                local prefix, nines = string.match(value, '^(.-)(9*)$')
                local zeroes = string.rep('0', #nines)
                if prefix == '' then return '1' .. zeroes end
                local digit = tonumber(string.sub(prefix, -1)) + 1
                return string.sub(prefix, 1, -2) .. tostring(digit) .. zeroes
            end

            local kind = redis.call('TYPE', KEYS[1]).ok
            local total, outliers = '0', '0'
            if kind == 'hash' then
                local values = redis.call('HMGET', KEYS[1], 'total', 'outliers')
                total, outliers = values[1], values[2]
                if not validCount(total) or total == '0' or total == maxCount
                    or not validCount(outliers) or greater(outliers, total) then
                    return false
                end
            elseif kind ~= 'none' then
                return false
            end
            total = increment(total)
            if ARGV[1] == '1' then outliers = increment(outliers) end
            redis.call('HSET', KEYS[1], 'total', total, 'outliers', outliers)
            return string.format('%.17g', tonumber(outliers) / tonumber(total))
            """;

    public static DqOutlierObservation fromFields(List<?> values) {
        if (values == null || values.size() != FIELDS.size()) {
            throw new IllegalStateException("Incomplete Redis DQ outlier observation response");
        }
        long total = count(values.get(0));
        long outliers = count(values.get(1));
        return total > 0 && outliers >= 0 && outliers <= total ? new DqOutlierObservation(total, outliers) : null;
    }

    private static long count(Object value) {
        if (!(value instanceof String text)) return -1;
        try {
            long count = Long.parseLong(text);
            return Long.toString(count).equals(text) ? count : -1;
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    public double rate() {
        return (double) outliers / total;
    }
}
