-- Physical cleanup of silent riders. Removes a rider from geo and presence only if its presence
-- score is still stale, so a fresh ping that raced the sweeper is never undone.
-- KEYS[1] geo:riders, KEYS[2] presence:riders
-- ARGV[1] cutoff (epoch ms): stale means score <= cutoff; ARGV[2..] candidate rider ids
-- Returns a flat list {riderId, lastSeenMs, ...} of the riders actually removed.
local cutoff = tonumber(ARGV[1])
local removed = {}
for i = 2, #ARGV do
  local score = tonumber(redis.call('ZSCORE', KEYS[2], ARGV[i]))
  if score ~= nil and score <= cutoff then
    redis.call('ZREM', KEYS[1], ARGV[i])
    redis.call('ZREM', KEYS[2], ARGV[i])
    removed[#removed + 1] = ARGV[i]
    removed[#removed + 1] = tostring(score)
  end
end
return removed
