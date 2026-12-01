-- KEYS stock and transfer receipts; ARGV number, sku, requested, pool/bucket/give.
local previous=redis.call('HGET',KEYS[2],ARGV[1])
if previous then return tonumber(previous) end
local moved=tonumber(ARGV[3])
local ttl=redis.call('EXPIRETIME',KEYS[1])
if ttl < 0 then return redis.error_reply('stock window missing') end
if ARGV[4]=='give' then
    redis.call('HINCRBY',KEYS[1],ARGV[2],moved)
else
    local left=tonumber(redis.call('HGET',KEYS[1],ARGV[2]) or 0)
    if ARGV[4]=='bucket' then left=math.ceil(left/2) end
    moved=math.min(moved,left)
    redis.call('HINCRBY',KEYS[1],ARGV[2],-moved)
end
redis.call('HSET',KEYS[2],ARGV[1],moved)
redis.call('EXPIREAT',KEYS[2],ttl)
return moved
