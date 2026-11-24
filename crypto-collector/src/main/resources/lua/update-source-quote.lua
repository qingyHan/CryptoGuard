-- 心跳表示到达，不表示这笔成交有资格成为报价。
local clock = redis.call('TIME')
local now = tonumber(clock[1]) * 1000 + math.floor(tonumber(clock[2]) / 1000)
for i = 4, #KEYS do
    redis.call('SET', KEYS[i], tostring(now), 'PX', ARGV[7])
end
if ARGV[1] ~= '1' then return 2 end
local validUntil = tonumber(ARGV[3])
if validUntil <= now then return 3 end
local previous = redis.call('GET', KEYS[1])
if previous then
    local ok, state = pcall(cjson.decode, previous)
    if ok and type(state) == 'table' then
        local previousTime = tonumber(state.eventTime)
        if previousTime and previousTime > tonumber(ARGV[2]) then return 0 end
    end
end
-- 三个读侧投影共享绝对有效期，重放不能刷新报价年龄。
redis.call('SET', KEYS[1], ARGV[4], 'PXAT', ARGV[3])
redis.call('SET', KEYS[2], ARGV[5], 'PXAT', ARGV[3])
redis.call('SET', KEYS[3], ARGV[6], 'PXAT', ARGV[3])
return 1
