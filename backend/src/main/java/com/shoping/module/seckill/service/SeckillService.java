package com.shoping.module.seckill.service;

import com.shoping.module.seckill.entity.SeckillActivity;
import com.shoping.module.seckill.vo.SeckillResultVO;

import java.util.List;

/**
 * 秒杀预扣服务：Redis Lua 原子扣库存 + 一人一单 + 幂等落库。
 * 当前阶段只做预扣（record 状态=1），异步下单留待下一步接 MQ。
 */
public interface SeckillService {

    /** 管理端创建活动 */
    SeckillActivity create(Long skuId, java.math.BigDecimal seckillPrice, int totalStock,
                           java.time.LocalDateTime start, java.time.LocalDateTime end, int perUserLimit);

    /** 管理端查活动列表 */
    List<SeckillActivity> listActivities();

    /** 预热库存到 Redis（管理端在活动开始时调用，SETNX 不覆盖已有进度） */
    void warmUp(Long activityId);

    /** 抢购：返回抢购结果，失败抛业务异常 */
    SeckillResultVO deduct(Long activityId, Long userId, String requestId);

    /** 查询当前用户对某活动的抢购结果 */
    SeckillResultVO queryResult(Long activityId, Long userId);
}
