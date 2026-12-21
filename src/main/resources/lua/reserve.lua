-- KEYS: stock, session buyers, buyer orders, Kafka dispatch backlog
-- ARGV: buyer, order id, session id, serialized reservation, sale start ms, sale end ms
local prior = redis.call('HGET', KEYS[2], ARGV[1])
if prior then return 'EXISTING:' .. prior end
local now = redis.call('TIME')
local ms = now[1] * 1000 + math.floor(now[2] / 1000)
if ms < tonumber(ARGV[5]) then return 'NOT_OPEN' end
if ms >= tonumber(ARGV[6]) then return 'CLOSED' end
if tonumber(redis.call('GET', KEYS[1]) or '0') <= 0 then return 'SOLD_OUT' end
redis.call('DECR', KEYS[1])
redis.call('HSET', KEYS[2], ARGV[1], ARGV[2])
redis.call('HSET', KEYS[3], ARGV[2], ARGV[3])
redis.call('HSET', KEYS[4], ARGV[2], ARGV[4])
return 'ACCEPTED:' .. ARGV[2]
