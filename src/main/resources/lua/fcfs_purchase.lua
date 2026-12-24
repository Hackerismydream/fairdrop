-- KEYS window, stock, bitmap, reservations; ARGV user, sku, order.
local w=redis.call('HMGET',KEYS[1],'ready','cancelled','opens','closes','expiry')
if w[1]~='1' then return 'SALE_NOT_READY' end
if w[2]=='1' then return 'SALE_CANCELLED' end
local t=redis.call('TIME')
local ms=t[1]*1000+math.floor(t[2]/1000)
if ms<tonumber(w[3]) then return 'SALE_NOT_OPEN' end
if ms>=tonumber(w[4]) then return 'SALE_CLOSED' end
if redis.call('GETBIT',KEYS[3],ARGV[1])==1 then
    return redis.call('HGET',KEYS[4],ARGV[1]) or 'ALREADY_HAS_ORDER'
end
local n=redis.call('HGET',KEYS[2],ARGV[2])
if not n then return 'SKU_NOT_ON_SALE' end
if tonumber(n)<=0 then return 'EMPTY' end
local value=ARGV[3]..'|'..ARGV[2]..'|R|'..ms
redis.call('SETBIT',KEYS[3],ARGV[1],1)
redis.call('HINCRBY',KEYS[2],ARGV[2],-1)
redis.call('HSET',KEYS[4],ARGV[1],value)
redis.call('EXPIREAT',KEYS[3],w[5])
redis.call('EXPIREAT',KEYS[4],w[5])
return value
