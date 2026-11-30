-- KEYS reservations, stock, bitmap; ARGV user, order, action, grace in ms.
local value=redis.call('HGET',KEYS[1],ARGV[1])
if not value then return 'MISSING' end
local no,sku,state,ms=string.match(value,'^([^|]+)|([^|]+)|([RCP])|(%d+)$')
if no~=ARGV[2] then return 'MISSING' end
local action=ARGV[3]
if action=='confirm' or action=='claim' or action=='reclaim' then
    local next=action=='confirm' and 'C' or 'P'
    if state~='P' then redis.call('HSET',KEYS[1],ARGV[1],no..'|'..sku..'|'..next..'|'..ms) end
    return state
end
if action=='compensate' then
    if state~='R' then return state end
    local t=redis.call('TIME')
    if t[1]*1000+math.floor(t[2]/1000)-tonumber(ms)<tonumber(ARGV[4]) then return 'YOUNG' end
elseif action=='return' then
    if state~='P' then return state end
elseif action~='HAS_ORDER' and action~='OVERSOLD' then
    return redis.error_reply('unknown transition')
end
redis.call('HDEL',KEYS[1],ARGV[1])
if action~='OVERSOLD' then redis.call('HINCRBY',KEYS[2],sku,1) end
if action=='compensate' or action=='OVERSOLD' then redis.call('SETBIT',KEYS[3],ARGV[1],0) end
return 'DONE'
