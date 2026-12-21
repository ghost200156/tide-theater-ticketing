-- If the lease expired during the read, a newer rebuild or invalidation may own the key.
if redis.call('GET', KEYS[1]) == ARGV[1] then
  redis.call('PSETEX', KEYS[2], ARGV[2], ARGV[3])
  return 1
end
return 0
