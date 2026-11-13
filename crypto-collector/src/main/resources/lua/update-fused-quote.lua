-- 0 表示被替代或过期，1 表示有效报价已写入，2 表示已写入不可用标记。
-- 计算开始较早的快照不能覆盖较新的发布或不可用标记。
local previous = redis.call('GET', KEYS[1])
if previous then
    local ok, state = pcall(cjson.decode, previous)
    if ok and type(state) == 'table' then
        local generatedAt = tonumber(state.generatedAt)
        if generatedAt and generatedAt > tonumber(ARGV[1]) then return 0 end
    end
end
if ARGV[2] ~= '1' then
    redis.call('SET', KEYS[1], ARGV[4], 'PX', ARGV[6])
    redis.call('DEL', KEYS[2])
    return 2
end
local clock = redis.call('TIME')
local now = tonumber(clock[1]) * 1000 + math.floor(tonumber(clock[2]) / 1000)
if tonumber(ARGV[3]) <= now then return 0 end
redis.call('SET', KEYS[1], ARGV[4], 'PXAT', ARGV[3])
redis.call('SET', KEYS[2], ARGV[5], 'PXAT', ARGV[3])
return 1
