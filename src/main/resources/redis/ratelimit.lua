-- Token bucket, one atomic step per request.
-- KEYS[1] bucket key
-- ARGV[1] refill rate in tokens per second, ARGV[2] burst (capacity),
-- ARGV[3] now in epoch millis, or 0 to use the Redis server clock (consistent across app instances)
-- Returns {allowed (0/1), remaining tokens, retry-after ms, ms until the bucket is full}
local rate = tonumber(ARGV[1])
local burst = tonumber(ARGV[2])
local now = tonumber(ARGV[3])
if now <= 0 then
  local t = redis.call('TIME')
  now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
end

local data = redis.call('HMGET', KEYS[1], 'tokens', 'ts')
local tokens = tonumber(data[1])
local ts = tonumber(data[2])
if tokens == nil or ts == nil then
  tokens = burst
  ts = now
end

local elapsed = math.max(0, now - ts)
tokens = math.min(burst, tokens + elapsed * rate / 1000)

local allowed = 0
local retry = 0
if tokens >= 1 then
  tokens = tokens - 1
  allowed = 1
else
  retry = math.ceil((1 - tokens) * 1000 / rate)
end

redis.call('HSET', KEYS[1], 'tokens', tostring(tokens), 'ts', tostring(math.max(now, ts)))
-- An idle bucket is full again after burst/rate seconds; keep it for twice that, then let it expire.
redis.call('PEXPIRE', KEYS[1], math.max(1000, math.ceil(burst / rate * 1000 * 2)))

return {allowed, math.floor(tokens), retry, math.ceil((burst - tokens) * 1000 / rate)}
