-- 秒杀库存原子预扣：判断库存 + 判断重复抢 + 扣减 + 记录用户，四条命令在 Redis 内原子执行
-- KEYS[1] = 秒杀库存 key（值为剩余数量）
-- KEYS[2] = 已抢用户 Set key
-- ARGV[1] = 当前用户 id
--
-- 返回码：
--   >= 0  成功，值为扣减后的剩余库存
--   -1    库存不足 / 活动未预热（key 不存在）
--   -2    重复抢购（该用户已抢过，一人一单）

local stockKey = KEYS[1]
local userSetKey = KEYS[2]
local userId = ARGV[1]

local stock = tonumber(redis.call('GET', stockKey) or '-1')
if stock <= 0 then
  return -1
end

if redis.call('SISMEMBER', userSetKey, userId) == 1 then
  return -2
end

redis.call('DECR', stockKey)
redis.call('SADD', userSetKey, userId)
return stock - 1
