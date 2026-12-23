-- One rider location ping, atomic, a single round trip.
-- KEYS[1] geo:riders (GEO)      KEYS[2] presence:riders (ZSET score = last ping, epoch ms)
-- KEYS[3] rider:{id}:loc (HASH) KEYS[4] rider:{id}:orders (SET of active order ids)
-- ARGV: 1 riderId, 2 lng, 3 lat, 4 now (epoch ms, the app Clock), 5 ts (position time, epoch ms),
--       6 heading ('' if absent), 7 speed ('' if absent)
-- Returns {applied (1/0), activeOrderId...}. An out-of-order position (ts older than the stored
-- one) is not applied, but presence is still refreshed: the rider is alive.
local id = ARGV[1]
local now = tonumber(ARGV[4])
local ts = tonumber(ARGV[5])
local prev = tonumber(redis.call('HGET', KEYS[3], 'ts'))
local applied = 1
if prev ~= nil and ts < prev and redis.call('ZSCORE', KEYS[1], id) then
  applied = 0
end
if applied == 1 then
  redis.call('GEOADD', KEYS[1], ARGV[2], ARGV[3], id)
  redis.call('HSET', KEYS[3], 'lat', ARGV[3], 'lng', ARGV[2], 'ts', ARGV[5],
    'heading', ARGV[6], 'speed', ARGV[7], 'seen', ARGV[4])
else
  redis.call('HSET', KEYS[3], 'seen', ARGV[4])
end
redis.call('ZADD', KEYS[2], now, id)
-- the last known position outlives the sweeper (support and GET /riders/{id}) but not forever
redis.call('EXPIRE', KEYS[3], 86400)
local res = redis.call('SMEMBERS', KEYS[4])
table.insert(res, 1, applied)
return res
