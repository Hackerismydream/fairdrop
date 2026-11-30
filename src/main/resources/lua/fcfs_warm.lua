-- KEYS window,stock,bitmap; ARGV step,expiry,followed by window, stock or user values.
if redis.call('HGET',KEYS[1],'ready')=='1' then return 0 end
if ARGV[1]=='stock' then
    redis.call('HSET',KEYS[1],'opens',ARGV[3],'closes',ARGV[4],'expiry',ARGV[2])
    for i=5,#ARGV,2 do redis.call('HSETNX',KEYS[2],ARGV[i],ARGV[i+1]) end
elseif ARGV[1]=='users' then
    for i=3,#ARGV do redis.call('SETBIT',KEYS[3],ARGV[i],1) end
else
    redis.call('HSET',KEYS[1],'ready','1')
end
for i=1,#KEYS do redis.call('EXPIREAT',KEYS[i],ARGV[2]) end
return 1
