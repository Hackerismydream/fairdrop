-- 原子地校验并消费登录验证码。
-- KEYS[1] 验证码 key，KEYS[2] 试错计数 key（两个 key 用同一个 hash tag，Redis Cluster 下落在同一个 slot）
-- ARGV[1] 用户提交的验证码，ARGV[2] 最多试错次数，ARGV[3] 计数 key 的过期秒数
-- 返回：1 通过（验证码已删除，不能再用）；0 不匹配；-1 不存在或已过期；-2 试错次数用完（验证码已作废）
local stored = redis.call('GET', KEYS[1])
if not stored then
    return -1
end
if stored == ARGV[1] then
    redis.call('DEL', KEYS[1], KEYS[2])
    return 1
end
local attempts = redis.call('INCR', KEYS[2])
if attempts == 1 then
    redis.call('EXPIRE', KEYS[2], tonumber(ARGV[3]))
end
if attempts >= tonumber(ARGV[2]) then
    redis.call('DEL', KEYS[1], KEYS[2])
    return -2
end
return 0
