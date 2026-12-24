-- 登记受理：一个脚本里原子地完成「是否在登记窗口内」「一人一签去重」「记下首次受理的款式和时间」，
-- BROKER_CONFIRM 下还管重发冷却和核对模式，对照组还顺带 XADD。
--
-- KEYS[1] 登记窗口 Hash（opensAtMs、closesAtMs，epoch 毫秒；runId、verifySince 见下），由应用预热
-- KEYS[2] 去重 BitMap，偏移量是用户 id（稠密的自增编号）
-- KEYS[3] 首次受理 Hash：field 是用户 id，值是「款式 id:受理时间毫秒」
-- KEYS[4] 这个用户的重发冷却（String，带过期时间；只有 BROKER_CONFIRM 读写）
-- KEYS[5] 对照组的 Stream（只有 ARGV[2] == 'stream' 时才传、才写）
-- 前四个 key 都用 {dropId} 作 hash tag，在 Redis Cluster 下落在同一个 slot。
-- ARGV[1] 用户 id，ARGV[2] 模式 'broker' | 'stream'，ARGV[3] 发售 id，ARGV[4] 款式 id，ARGV[5] 重发冷却毫秒，
-- ARGV[6] '1' 表示打开「重启后才开放的发售不进核对模式」（fairdrop.registration.verify.restart-exemption）
--
-- 返回 {结果码, Redis 当前时间毫秒, 首次受理的款式 id, 首次受理时间毫秒, 这次能不能发消息 1/0, 核对模式 0/1/2}：
--    1 新登记（去重位刚从 0 变成 1）
--    0 已存在，这次选的款式和首次一样
--   -4 已存在，这次选的款式和首次不一样（款式在首次受理时就定了，不能换）
--   -1 还没开放
--   -2 已截止（截止时间不含：now == closesAtMs 已截止）
--   -3 窗口没预热（应用从数据库加载后重试）
-- -1、-2、-3 只带前两项。核对模式：0 不在，1 在，2 这一次刚进入或者重新进入（应用记一行日志）。
--
-- 核对模式（只有 BROKER_CONFIRM）：窗口里的 runId 是这场发售的数据「一直在它上面写」的那个 Redis 进程的 run_id。
-- 执行脚本的进程和它不一样（切主到从节点、或者重启过），这个进程就可能缺了最近几百毫秒的写入：有人的去重位和
-- 首次受理记录丢了，他再提交会被当成新登记、换个款式也看不出来。所以在别的进程上执行时，把 runId 改成这个进程、
-- verifySince 记成现在，这场发售进入核对模式：去重位和首次受理记录照常读写（挡重复、限流），但应用不再拿它们
-- 回答「成功」，只认库里的行。核对模式里又切了一次主，也一样重记：退出前的静置期从最近一次换进程算起。
-- verifySince 只有退出流程按库重建完之后才删（见 verify_leave.lua），预热不碰它，也不碰 runId（见 warm_window.lua）。
--
-- 重启豁免（ARGV[6] == '1'）：进程换了，但能确定当前进程是重启出来的、没当过从节点，而且这场发售在当前进程启动之后
-- 才开放，就只把 runId 改成当前进程，不进核对模式。旧进程活着的时候这场发售还没开放，脚本对它只会返回 -1，
-- 没有受理过任何登记，也就没有东西可丢。判断依据见 docs/design.md「切主之后：核对模式」里的实测：
--   重启（正常关机、崩溃都一样）出来的主节点：role:master，master_replid2 全是 0，second_repl_offset:-1，
--   total_net_repl_input_bytes:0；从节点 REPLICAOF NO ONE 之后 master_replid2 是旧主的复制 ID，
--   second_repl_offset 不是 -1，total_net_repl_input_bytes 大于 0。四项都对得上才豁免。
-- 当前进程的启动时刻取上界：INFO 的 uptime_in_seconds 是两个整秒相减，真正的启动时刻在
-- [TIME 的秒 - uptime, TIME 的秒 - uptime + 1) 里，取 + 1 那一头，开放时间只会被判得更「早」，不会误豁免。
-- 重启前窗口已经开着的发售照旧进核对模式：AOF 是 everysec，崩溃可能丢最后一秒的写入，脚本分不清正常关机和崩溃。

-- 所有实例都以 Redis 的时钟为准，不用应用本机时钟。Redis 7 按效果复制脚本，先调 TIME 再写是允许的。
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local nowText = string.format('%.0f', now)

local window = redis.call('HMGET', KEYS[1], 'opensAtMs', 'closesAtMs', 'runId', 'verifySince')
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

-- 当前进程是重启出来的、没当过从节点，并且在 opensAtMs 之前（含）就已经启动了。只在 runId 对不上时调，
-- 平时的路径不多调 INFO。
-- 前提：window 里记的旧进程在当前进程启动之前就已经停了（同一个节点重启）。脚本只看得到当前进程自己，
-- 看不到旧进程什么时候停的：从备份或 AOF 拷贝提前起好的备用实例（没当过从节点），旧主开放后还在受理，
-- 应用再切到它，它和重启出来的一样会通过这几项检查，旧主开放后受理的登记丢了也不进核对模式。这种拓扑要把开关关掉
local function restartedBeforeOpening(serverInfo, opensAtMs)
    local uptime = tonumber(string.match(serverInfo, 'uptime_in_seconds:(%d+)'))
    if not uptime then
        return false
    end
    local startedAtMs = (tonumber(t[1]) - uptime + 1) * 1000
    if tonumber(opensAtMs) < startedAtMs then
        return false
    end
    local info = redis.call('INFO', 'replication', 'stats')
    return string.match(info, 'role:(%a+)') == 'master'
        and string.match(info, 'master_replid2:(%x+)') == string.rep('0', 40)
        and string.match(info, 'second_repl_offset:(%-?%d+)') == '-1'
        and string.match(info, 'total_net_repl_input_bytes:(%d+)') == '0'
end

-- 对照组保持原版做法，不判核对模式，也不多调一次 INFO
local verify = 0
if broker then
    local server = redis.call('INFO', 'server')
    local me = string.match(server, 'run_id:(%x+)')
    if not window[3] then
        -- 窗口里没有 runId（加进程身份之前预热的窗口）：认下当前这个
        redis.call('HSET', KEYS[1], 'runId', me)
    elseif window[3] ~= me then
        if ARGV[6] == '1' and restartedBeforeOpening(server, window[1]) then
            redis.call('HSET', KEYS[1], 'runId', me)
        else
            redis.call('HSET', KEYS[1], 'runId', me, 'verifySince', nowText)
            verify = 2
        end
    end
    if verify == 0 and window[4] then
        verify = 1
    end
end

-- SETBIT 返回旧值：判断「登记过没有」和「记下这次登记」是同一条命令
local old = redis.call('SETBIT', KEYS[2], ARGV[1], 1)
if old == 0 then
    -- 首次受理：记下款式和时间。以后重发、回显都用这一份，不用后来请求里的，
    -- 否则重发的款式和先进队列的那条不一样，落库的是先到的那条，告诉用户的却是后来的
    redis.call('HSET', KEYS[3], ARGV[1], ARGV[4] .. ':' .. nowText)
    if broker then
        -- 这次要发消息：冷却从现在开始，冷却期内同一个人再提交不重发
        redis.call('SET', KEYS[4], '1', 'PX', ARGV[5])
        return {1, now, tonumber(ARGV[4]), now, 1, verify}
    end
    redis.call('XADD', KEYS[5], '*',
        'dropId', ARGV[3], 'userId', ARGV[1], 'skuId', ARGV[4], 'acceptedAtMs', nowText)
    return {1, now, tonumber(ARGV[4]), now, 0, 0}
end

-- 去重位本来就在。首次受理记录和去重位在同一个脚本里写，正常一定有；加首次受理记录之前留下的去重位没有记录，
-- 这时把这一次补记成首次受理，免得取不到
redis.call('HSETNX', KEYS[3], ARGV[1], ARGV[4] .. ':' .. nowText)
local first = redis.call('HGET', KEYS[3], ARGV[1])
local sep = string.find(first, ':', 1, true)
local firstSku = string.sub(first, 1, sep - 1)
local firstAt = tonumber(string.sub(first, sep + 1))
if firstSku ~= ARGV[4] then
    return {-4, now, tonumber(firstSku), firstAt, 0, verify}
end

-- 款式一样：拿到冷却才让应用重发。冷却期内说明上一条（首次或上一次重发）可能还在等确认，
-- 或者已经确认、在队列里排着；这时再发一条只会加重积压
local permit = 0
if broker and redis.call('SET', KEYS[4], '1', 'NX', 'PX', ARGV[5]) then
    permit = 1
end
return {0, now, tonumber(firstSku), firstAt, permit, verify}
