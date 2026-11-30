-- 用数据库里的最大已提交序号修复回退的计数器。按十进制字符串比较，使 INCR 保留有符号 64 位精度。
local current=redis.call('GET',KEYS[1]) or '0'
local minimum=ARGV[1]
if #current<#minimum or (#current==#minimum and current<minimum) then
    redis.call('SET',KEYS[1],minimum)
end
redis.call('INCR',KEYS[1])
redis.call('EXPIREAT',KEYS[1],ARGV[2])
return redis.call('GET',KEYS[1])
