local count = tonumber(redis.call('GET', KEYS[1]) or '0')
if count >= tonumber(ARGV[1]) then
    return math.max(1, redis.call('PTTL', KEYS[1]))
end
if count == 0 then
    redis.call('PSETEX', KEYS[1], ARGV[2], 1)
else
    redis.call('INCR', KEYS[1])
end
return 0
