local failedKey, pendingKey = KEYS[1], KEYS[2]
local operation, attempt = ARGV[1], ARGV[2]
local limit, window = tonumber(ARGV[3]), tonumber(ARGV[4])
local time = redis.call('TIME')
local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
local lease = 30000
redis.call('ZREMRANGEBYSCORE', pendingKey, '-inf', now)

if operation == 'reserve' then
    local failed = tonumber(redis.call('GET', failedKey) or '0')
    if failed >= limit then
        return math.max(1, redis.call('PTTL', failedKey))
    end
    if failed + redis.call('ZCARD', pendingKey) >= limit then
        local first = redis.call('ZRANGE', pendingKey, 0, 0, 'WITHSCORES')
        local wait = tonumber(first[2]) - now
        if failed > 0 then
            wait = math.min(wait, math.max(1, redis.call('PTTL', failedKey)))
        end
        return wait
    end
    redis.call('ZADD', pendingKey, now + lease, attempt)
    redis.call('PEXPIRE', pendingKey, lease)
    return 0
end

if redis.call('ZREM', pendingKey, attempt) == 1 and operation == 'failure' then
    local count = redis.call('INCR', failedKey)
    if count >= limit then
        redis.call('PEXPIRE', failedKey, ARGV[5])
    elseif count == 1 then
        redis.call('PEXPIRE', failedKey, window)
    end
end
return 0
