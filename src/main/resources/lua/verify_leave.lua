-- 退出核对模式：删掉登记窗口里的 verifySince。
-- 应用要先确认静置期过了、队列排空了、按库把去重位和首次受理记录重建完，再调这个脚本（见 RegistrationVerifyRecovery）。
--
-- KEYS[1] 登记窗口 Hash
-- ARGV[1] 开始检查时读到的 verifySince，ARGV[2] 开始检查时读到的当前进程 run_id
--
-- 三样都对得上才删，返回 1；否则什么都不改，返回 0：
--   verifySince 变了：检查的这段时间里又切了一次主（register.lua 重记了），或者别的实例已经退出过；
--   当前进程不是开始检查时那个：重建的这段时间里切了主，刚才写的可能又丢了，要在新进程上重新来一遍；
--   窗口记的 runId 不是当前进程：切主之后这个进程上还没执行过登记脚本，verifySince 还是上一个进程记的，
--   静置期没从这次换进程算起。等下一次登记把它重记成现在，再按新的时间等。

local window = redis.call('HMGET', KEYS[1], 'verifySince', 'runId')
if not window[1] or window[1] ~= ARGV[1] then
    return 0
end
local me = string.match(redis.call('INFO', 'server'), 'run_id:(%x+)')
if me ~= ARGV[2] or window[2] ~= me then
    return 0
end
redis.call('HDEL', KEYS[1], 'verifySince')
return 1
