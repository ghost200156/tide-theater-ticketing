-- Leave order history intact. Release only the matching buyer reservation, once.
if redis.call('HGET', KEYS[2], ARGV[1]) == ARGV[2] then
  redis.call('INCR', KEYS[1])
  redis.call('HDEL', KEYS[2], ARGV[1])
  return 1
end
return 0
