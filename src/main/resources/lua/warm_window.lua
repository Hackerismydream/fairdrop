-- 预热登记窗口：写开放、截止时间（覆盖旧值，数据库是窗口的事实来源），设过期时间，并记下预热它的 Redis 进程。
--
-- KEYS[1] 登记窗口 Hash，KEYS[2] 去重 BitMap，KEYS[3] 首次受理 Hash（都用 {dropId} 作 hash tag）
-- ARGV[1] opensAtMs，ARGV[2] closesAtMs，ARGV[3] 过期时刻（epoch 毫秒），ARGV[4] '1' 表示库里已经有这场发售的登记
--
-- 返回 1：窗口原来不在、库里却已经有登记，这次从核对模式开始；否则返回 0。
--
-- runId 只在窗口第一次建出来时写，之后的预热（应用启动、改截止时间）都不碰它，也不碰 verifySince：
-- 否则切主之后应用一重启、一预热，就把新进程当成了预热这场发售的那个，核对模式被绕过去。
-- 窗口原来不在、库里却已经有登记，说明这个进程丢过这场发售的数据（比如切主时窗口还没复制过来），
-- 去重位和首次受理记录也靠不住，直接从核对模式开始。

local fresh = redis.call('EXISTS', KEYS[1]) == 0
redis.call('HSET', KEYS[1], 'opensAtMs', ARGV[1], 'closesAtMs', ARGV[2])
local me = string.match(redis.call('INFO', 'server'), 'run_id:(%x+)')
local entered = 0
if fresh and ARGV[4] == '1' then
    local t = redis.call('TIME')
    local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
    redis.call('HSET', KEYS[1], 'runId', me, 'verifySince', string.format('%.0f', now))
    entered = 1
else
    redis.call('HSETNX', KEYS[1], 'runId', me)
end
redis.call('PEXPIREAT', KEYS[1], ARGV[3])
-- 去重位和首次受理记录顺手建出来（偏移量 0、field 0 不会被用到：用户 id 从 1 开始），过期时间从一开始就在，
-- 脚本里往已有的 key 上写不会把过期时间弄丢
redis.call('SETBIT', KEYS[2], 0, 0)
redis.call('PEXPIREAT', KEYS[2], ARGV[3])
redis.call('HSET', KEYS[3], '0', '')
redis.call('PEXPIREAT', KEYS[3], ARGV[3])
return entered
