-- KEYS stock and reservations from one hash slot. Both reflect the same instant.
return {redis.call('HGETALL',KEYS[1]),redis.call('HGETALL',KEYS[2])}
