-- 同桶的退款/补偿与完成凭据在一个脚本内提交。回复丢失时凭据可以证明已经加过库存。
local action=ARGV[3]
local receipt=redis.call('HGET',KEYS[4],ARGV[2])
local value=redis.call('HGET',KEYS[1],ARGV[1])
if not value or string.match(value,'^([^|]+)')~=ARGV[2] then
    if action=='return' and receipt=='RETURN' then return 'REPLAY' end
    if (action=='compensate' or action=='restore_compensation') and receipt=='COMPENSATED' then return 'REPLAY' end
    return 'MISSING'
end
local no,sku,state,ms=string.match(value,'^([^|]+)|([^|]+)|([RCP])|(%d+)$')
if not no or sku~=ARGV[5] then return 'MISSING' end
if action=='confirm' or action=='claim' or action=='reclaim' then
    local next=action=='confirm' and 'C' or 'P'
    if state~='P' then
        if action=='reclaim' then
            local expiry=redis.call('EXPIRETIME',KEYS[2])
            if expiry<0 then return 'MISSING' end
            redis.call('HINCRBY',KEYS[5],no,1)
            redis.call('EXPIREAT',KEYS[5],expiry)
        end
        redis.call('HSET',KEYS[1],ARGV[1],no..'|'..sku..'|'..next..'|'..ms)
    end
    return state
end
-- 同一脚本会删预留并写退还凭据。两者同时存在时无法判断库存是否已经加过。
if receipt and (action=='return' or action=='compensate' or action=='restore_compensation') then return 'CONFLICT' end
if action=='compensate' then
    if state~='R' then return state end
    local t=redis.call('TIME')
    if t[1]*1000+math.floor(t[2]/1000)-tonumber(ms)<tonumber(ARGV[4]) then return 'YOUNG' end
elseif action~='return' and action~='restore_compensation' and action~='HAS_ORDER' and action~='OVERSOLD' then
    return redis.error_reply('unknown transition')
end
-- return 仅由持有已提交购买和 COUNTED 关单凭据的调用方执行，同单号 R/C 也属于该笔归还。
local ttl=redis.call('EXPIRETIME',KEYS[2])
if ttl<0 or redis.call('HEXISTS',KEYS[2],sku)==0 then return 'MISSING' end
redis.call('HDEL',KEYS[1],ARGV[1])
if action~='OVERSOLD' then redis.call('HINCRBY',KEYS[2],sku,1) end
if action=='return' or action=='compensate' or action=='restore_compensation' then
    redis.call('HSET',KEYS[4],no,action=='return' and 'RETURN' or 'COMPENSATED')
    redis.call('EXPIREAT',KEYS[4],ttl)
end
if action=='compensate' or action=='restore_compensation' or action=='OVERSOLD' then redis.call('SETBIT',KEYS[3],ARGV[1],0) end
return 'DONE'
