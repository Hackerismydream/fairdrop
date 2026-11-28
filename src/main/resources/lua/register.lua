-- 登记受理：一个脚本里原子地完成「是否在登记窗口内」「一人一签去重」，对照组还顺带 XADD。
--
-- KEYS[1] 登记窗口 Hash（opensAtMs、closesAtMs，epoch 毫秒），由应用预热
-- KEYS[2] 去重 BitMap，偏移量是用户 id（稠密的自增编号）
-- KEYS[3] 对照组的 Stream（只有 ARGV[2] == 'stream' 时才传、才写；BROKER_CONFIRM 只传前两个 key）
-- ARGV[1] 用户 id，ARGV[2] 模式 'broker' | 'stream'，ARGV[3] 发售 id，ARGV[4] 款式 id
--
-- 返回 {结果码, Redis 当前时间毫秒}：
--    1 新登记（去重位刚从 0 变成 1）
--    0 已存在（去重位本来就是 1）
--   -1 还没开放
--   -2 已截止（截止时间不含：now == closesAtMs 已截止）
--   -3 窗口没预热（应用从数据库加载后重试）
-- 每个分支都带上时间：新登记和重发都要用它当受理时间。

-- 所有实例都以 Redis 的时钟为准，不用应用本机时钟。Redis 7 按效果复制脚本，先调 TIME 再写是允许的。
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)

local window = redis.call('HMGET', KEYS[1], 'opensAtMs', 'closesAtMs')
if not window[1] or not window[2] then
    return {-3, now}
end
if now < tonumber(window[1]) then
    return {-1, now}
end
-- 先判窗口再判去重：截止后一律拒收，去重位已经存在的人也不例外，开抽前检查才站得住
if now >= tonumber(window[2]) then
    return {-2, now}
end

-- SETBIT 返回旧值：判断「登记过没有」和「记下这次登记」是同一条命令
local old = redis.call('SETBIT', KEYS[2], ARGV[1], 1)
if old == 1 then
    return {0, now}
end

if ARGV[2] == 'stream' then
    redis.call('XADD', KEYS[3], '*',
        'dropId', ARGV[3], 'userId', ARGV[1], 'skuId', ARGV[4],
        'acceptedAtMs', string.format('%.0f', now))
end
return {1, now}
