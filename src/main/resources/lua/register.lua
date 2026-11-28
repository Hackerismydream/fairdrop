-- 登记受理：一个脚本里原子地完成「是否在登记窗口内」「一人一签去重」「记下首次受理的款式和时间」，
-- BROKER_CONFIRM 下还管重发冷却，对照组还顺带 XADD。
--
-- KEYS[1] 登记窗口 Hash（opensAtMs、closesAtMs，epoch 毫秒），由应用预热
-- KEYS[2] 去重 BitMap，偏移量是用户 id（稠密的自增编号）
-- KEYS[3] 首次受理 Hash：field 是用户 id，值是「款式 id:受理时间毫秒」
-- KEYS[4] 这个用户的重发冷却（String，带过期时间；只有 BROKER_CONFIRM 读写）
-- KEYS[5] 对照组的 Stream（只有 ARGV[2] == 'stream' 时才传、才写）
-- 前四个 key 都用 {dropId} 作 hash tag，在 Redis Cluster 下落在同一个 slot。
-- ARGV[1] 用户 id，ARGV[2] 模式 'broker' | 'stream'，ARGV[3] 发售 id，ARGV[4] 款式 id，ARGV[5] 重发冷却毫秒
--
-- 返回 {结果码, Redis 当前时间毫秒, 首次受理的款式 id, 首次受理时间毫秒, 这次能不能发消息 1/0}：
--    1 新登记（去重位刚从 0 变成 1）
--    0 已存在，这次选的款式和首次一样
--   -4 已存在，这次选的款式和首次不一样（款式在首次受理时就定了，不能换）
--   -1 还没开放
--   -2 已截止（截止时间不含：now == closesAtMs 已截止）
--   -3 窗口没预热（应用从数据库加载后重试）
-- -1、-2、-3 只带前两项。

-- 所有实例都以 Redis 的时钟为准，不用应用本机时钟。Redis 7 按效果复制脚本，先调 TIME 再写是允许的。
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local nowText = string.format('%.0f', now)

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

local broker = ARGV[2] == 'broker'

-- SETBIT 返回旧值：判断「登记过没有」和「记下这次登记」是同一条命令
local old = redis.call('SETBIT', KEYS[2], ARGV[1], 1)
if old == 0 then
    -- 首次受理：记下款式和时间。以后重发、回显都用这一份，不用后来请求里的，
    -- 否则重发的款式和先进队列的那条不一样，落库的是先到的那条，告诉用户的却是后来的
    redis.call('HSET', KEYS[3], ARGV[1], ARGV[4] .. ':' .. nowText)
    if broker then
        -- 这次要发消息：冷却从现在开始，冷却期内同一个人再提交不重发
        redis.call('SET', KEYS[4], '1', 'PX', ARGV[5])
        return {1, now, tonumber(ARGV[4]), now, 1}
    end
    redis.call('XADD', KEYS[5], '*',
        'dropId', ARGV[3], 'userId', ARGV[1], 'skuId', ARGV[4], 'acceptedAtMs', nowText)
    return {1, now, tonumber(ARGV[4]), now, 0}
end

-- 去重位本来就在。首次受理记录和去重位在同一个脚本里写，正常一定有；只有这一版之前留下的去重位没有记录，
-- 这时把这一次补记成首次受理，免得取不到
redis.call('HSETNX', KEYS[3], ARGV[1], ARGV[4] .. ':' .. nowText)
local first = redis.call('HGET', KEYS[3], ARGV[1])
local sep = string.find(first, ':', 1, true)
local firstSku = string.sub(first, 1, sep - 1)
local firstAt = tonumber(string.sub(first, sep + 1))
if firstSku ~= ARGV[4] then
    return {-4, now, tonumber(firstSku), firstAt, 0}
end

-- 款式一样：拿到冷却才让应用重发。冷却期内说明上一条（首次或上一次重发）可能还在等确认，
-- 或者已经确认、在队列里排着；这时再发一条只会加重积压
local permit = 0
if broker and redis.call('SET', KEYS[4], '1', 'NX', 'PX', ARGV[5]) then
    permit = 1
end
return {0, now, tonumber(firstSku), firstAt, permit}
