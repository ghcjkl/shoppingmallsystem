package com.shoping.module.seckill.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.shoping.common.enums.ErrorCode;
import com.shoping.common.exception.BusinessException;
import com.shoping.module.seckill.config.SeckillRedisConfig;
import com.shoping.module.seckill.entity.SeckillActivity;
import com.shoping.module.seckill.entity.SeckillRecord;
import com.shoping.module.seckill.mapper.SeckillActivityMapper;
import com.shoping.module.seckill.mapper.SeckillRecordMapper;
import com.shoping.module.seckill.service.SeckillService;
import com.shoping.module.seckill.vo.SeckillResultVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

/**
 * 秒杀预扣实现。
 *
 * 并发安全由三层保证：
 * 1. Redis Lua：库存判断 + 扣减 + 一人一单 Set 在一个脚本里原子完成；
 * 2. DB 唯一索引：uk_activity_user、uk_request 挡住 Redis 与 DB 之间的竞态；
 * 3. 失败回补：DB 写失败（含幂等冲突）时把 Redis 库存和 Set 标记回滚，避免少卖。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SeckillServiceImpl implements SeckillService {

    private static final String STOCK_KEY = "seckill:stock:";
    private static final String USER_SET_KEY = "seckill:users:";
    private static final long SCRIPT_SUCCESS = 0L;
    private static final long SCRIPT_SOLD_OUT = -1L;
    private static final long SCRIPT_DUPLICATE = -2L;
    private static final int RECORD_DEDUCTED = 1;

    private final StringRedisTemplate redis;
    private final DefaultRedisScript<Long> seckillDeductScript;
    private final SeckillActivityMapper activityMapper;
    private final SeckillRecordMapper recordMapper;

    @Override
    public SeckillActivity create(Long skuId, java.math.BigDecimal seckillPrice, int totalStock,
                                  LocalDateTime start, LocalDateTime end, int perUserLimit) {
        if (skuId == null || seckillPrice == null || seckillPrice.signum() <= 0
                || totalStock <= 0 || start == null || end == null || !end.isAfter(start)) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "秒杀活动参数不合法");
        }
        SeckillActivity activity = new SeckillActivity();
        activity.setSkuId(skuId);
        activity.setSeckillPrice(seckillPrice);
        activity.setTotalStock(totalStock);
        activity.setStartTime(start);
        activity.setEndTime(end);
        activity.setPerUserLimit(perUserLimit);
        activity.setStatus(0);
        activityMapper.insert(activity);
        return activity;
    }

    @Override
    public List<SeckillActivity> listActivities() {
        return activityMapper.selectList(new LambdaQueryWrapper<SeckillActivity>()
                .orderByDesc(SeckillActivity::getId));
    }

    @Override
    public void warmUp(Long activityId) {
        SeckillActivity activity = requireActivity(activityId);
        String stockKey = STOCK_KEY + activityId;
        // SETNX：已预热过就不覆盖，否则会把已抢走的库存又加回来
        Boolean set = redis.opsForValue().setIfAbsent(stockKey,
                String.valueOf(activity.getTotalStock()));
        if (Boolean.TRUE.equals(set)) {
            log.info("秒杀活动 {} 预热库存 {} 件到 Redis", activityId, activity.getTotalStock());
        }
    }

    @Override
    public SeckillResultVO deduct(Long activityId, Long userId, String requestId) {
        if (requestId == null || requestId.isBlank()) {
            throw new BusinessException(ErrorCode.SECKILL_REQUEST_INVALID);
        }
        SeckillActivity activity = requireActivity(activityId);
        validateWindow(activity);

        // 兜底预热：若尚未预热（库存 key 不存在），用活动总库存初始化。
        // SETNX 保证并发下只有一个请求初始化成功，不覆盖已有进度。
        redis.opsForValue().setIfAbsent(STOCK_KEY + activityId,
                String.valueOf(activity.getTotalStock()));

        // 幂等：同一请求号已处理过，直接返回既有结果，不再扣 Redis
        SeckillRecord existing = findByRequestId(requestId);
        if (existing != null) {
            return new SeckillResultVO(existing.getStatus(), -1, null);
        }

        String stockKey = STOCK_KEY + activityId;
        String userSetKey = USER_SET_KEY + activityId;
        Long result = redis.execute(seckillDeductScript,
                Arrays.asList(stockKey, userSetKey), userId.toString());

        if (result == null || result == SCRIPT_SOLD_OUT) {
            // key 不存在（未预热）或库存耗尽：都当作抢不到，避免用户无限重试打到 DB
            throw new BusinessException(ErrorCode.SECKILL_SOLD_OUT);
        }
        if (result == SCRIPT_DUPLICATE) {
            throw new BusinessException(ErrorCode.SECKILL_ALREADY_JOINED);
        }
        if (result != SCRIPT_SUCCESS && result < 0) {
            // Lua 返回剩余库存，>=0 即成功；这里是防御分支
            throw new BusinessException(ErrorCode.SECKILL_SOLD_OUT);
        }

        // Redis 预扣成功，落库记录。DB 唯一键冲突时回补 Redis，避免库存被多扣。
        try {
            SeckillRecord record = new SeckillRecord();
            record.setActivityId(activityId);
            record.setUserId(userId);
            record.setRequestId(requestId);
            record.setStatus(RECORD_DEDUCTED);
            recordMapper.insert(record);
        } catch (DuplicateKeyException e) {
            rollbackRedis(activityId, userId);
            SeckillRecord dup = findByRequestId(requestId);
            if (dup != null) {
                return new SeckillResultVO(dup.getStatus(), -1, null);
            }
            throw new BusinessException(ErrorCode.SECKILL_ALREADY_JOINED);
        }

        log.info("秒杀预扣成功：活动 {} 用户 {} 剩余 {}", activityId, userId, result);
        return new SeckillResultVO(RECORD_DEDUCTED, result.intValue(), null);
    }

    @Override
    public SeckillResultVO queryResult(Long activityId, Long userId) {
        SeckillRecord record = recordMapper.selectOne(new LambdaQueryWrapper<SeckillRecord>()
                .eq(SeckillRecord::getActivityId, activityId)
                .eq(SeckillRecord::getUserId, userId));
        if (record == null) {
            return new SeckillResultVO(0, -1, null);
        }
        return new SeckillResultVO(record.getStatus(), -1, null);
    }

    /** 回补：库存 +1，移除用户 Set 标记。DB 写失败时调用，保证不超卖也不少卖。 */
    private void rollbackRedis(Long activityId, Long userId) {
        redis.opsForValue().increment(STOCK_KEY + activityId, 1);
        redis.opsForSet().remove(USER_SET_KEY + activityId, userId.toString());
    }

    private SeckillActivity requireActivity(Long activityId) {
        SeckillActivity activity = activityMapper.selectById(activityId);
        if (activity == null) {
            throw new BusinessException(ErrorCode.SECKILL_NOT_FOUND);
        }
        return activity;
    }

    private void validateWindow(SeckillActivity activity) {
        LocalDateTime now = LocalDateTime.now();
        if (now.isBefore(activity.getStartTime())) {
            throw new BusinessException(ErrorCode.SECKILL_NOT_STARTED);
        }
        if (now.isAfter(activity.getEndTime())) {
            throw new BusinessException(ErrorCode.SECKILL_ENDED);
        }
    }

    private SeckillRecord findByRequestId(String requestId) {
        List<SeckillRecord> list = recordMapper.selectList(new LambdaQueryWrapper<SeckillRecord>()
                .eq(SeckillRecord::getRequestId, requestId));
        return list.isEmpty() ? null : list.get(0);
    }
}
