package com.shoping.module.seckill.service.impl;

import com.shoping.common.enums.ErrorCode;
import com.shoping.common.exception.BusinessException;
import com.shoping.module.seckill.config.SeckillRedisConfig;
import com.shoping.module.seckill.entity.SeckillActivity;
import com.shoping.module.seckill.entity.SeckillRecord;
import com.shoping.module.seckill.mapper.SeckillActivityMapper;
import com.shoping.module.seckill.mapper.SeckillRecordMapper;
import com.shoping.module.seckill.vo.SeckillResultVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 秒杀预扣服务单测：redis/DB 全 mock，验证 Lua 返回码分支与幂等/回补逻辑。
 * Lua 本身的原子性由真实 Redis 并发场景保证，这里测的是「拿到各返回码后 Service 怎么做」。
 */
@ExtendWith(MockitoExtension.class)
class SeckillServiceImplTest {

    @Mock private StringRedisTemplate redis;
    @Mock private ValueOperations<String, String> valueOps;
    @Mock private SetOperations<String, String> setOps;
    @Mock private DefaultRedisScript<Long> script;
    @Mock private SeckillActivityMapper activityMapper;
    @Mock private SeckillRecordMapper recordMapper;

    private SeckillServiceImpl service;
    private SeckillActivity activity;

    @BeforeEach
    void setUp() {
        service = new SeckillServiceImpl(redis, script, activityMapper, recordMapper);
        activity = new SeckillActivity();
        activity.setId(1L);
        activity.setSkuId(10L);
        activity.setSeckillPrice(new BigDecimal("9.90"));
        activity.setTotalStock(100);
        activity.setStartTime(LocalDateTime.now().minusHours(1));
        activity.setEndTime(LocalDateTime.now().plusHours(1));
        activity.setPerUserLimit(1);
        // 公共 stub 用 lenient：部分用例提前返回（窗口校验/空请求号），用不到这些 stub
        lenient().when(activityMapper.selectById(1L)).thenReturn(activity);
        lenient().when(redis.opsForValue()).thenReturn(valueOps);
        lenient().when(redis.opsForSet()).thenReturn(setOps);
        // 兜底预热：setIfAbsent 默认返回 true，表示由本次请求初始化
        lenient().when(valueOps.setIfAbsent(anyString(), anyString())).thenReturn(true);
    }

    @Test
    @DisplayName("Lua 返回剩余库存：预扣成功并落库记录状态=1")
    void deductSuccess() {
        when(redis.execute(any(DefaultRedisScript.class), anyList(), anyString())).thenReturn(7L);
        when(recordMapper.selectList(any())).thenReturn(List.of());   // 幂等查询：无历史

        SeckillResultVO result = service.deduct(1L, 100L, "req-001");

        assertThat(result.getStatus()).isEqualTo(1);
        assertThat(result.getRemainingStock()).isEqualTo(7);
        verify(recordMapper).insert(any(SeckillRecord.class));
    }

    @Test
    @DisplayName("Lua 返回 -1 售罄：抛 SECKILL_SOLD_OUT，不落库")
    void soldOut() {
        when(redis.execute(any(DefaultRedisScript.class), anyList(), anyString())).thenReturn(-1L);
        when(recordMapper.selectList(any())).thenReturn(List.of());

        assertThatThrownBy(() -> service.deduct(1L, 100L, "req-002"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.SECKILL_SOLD_OUT.getCode());
        verify(recordMapper, never()).insert(any(SeckillRecord.class));
    }

    @Test
    @DisplayName("Lua 返回 -2 重复抢：抛 SECKILL_ALREADY_JOINED")
    void duplicateJoin() {
        when(redis.execute(any(DefaultRedisScript.class), anyList(), anyString())).thenReturn(-2L);
        when(recordMapper.selectList(any())).thenReturn(List.of());

        assertThatThrownBy(() -> service.deduct(1L, 100L, "req-003"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.SECKILL_ALREADY_JOINED.getCode());
        verify(recordMapper, never()).insert(any(SeckillRecord.class));
    }

    @Test
    @DisplayName("幂等：同一 requestId 已存在，直接返回旧结果，不执行 Lua")
    void idempotentHit() {
        SeckillRecord old = new SeckillRecord();
        old.setStatus(1);
        old.setRequestId("req-004");
        // findByRequestId 命中
        when(recordMapper.selectList(any())).thenReturn(List.of(old));

        SeckillResultVO result = service.deduct(1L, 100L, "req-004");

        assertThat(result.getStatus()).isEqualTo(1);
        verify(redis, never()).execute(any(), anyList(), any());   // 关键：没再扣 Redis
    }

    @Test
    @DisplayName("DB 唯一键冲突（并发同用户）：回补 Redis 库存并移除用户 Set")
    void duplicateKeyRollsBackRedis() {
        when(redis.execute(any(DefaultRedisScript.class), anyList(), anyString())).thenReturn(5L);
        when(recordMapper.selectList(any())).thenReturn(List.of());
        when(recordMapper.insert(any(SeckillRecord.class))).thenThrow(new DuplicateKeyException("uk"));

        // 冲突后 findByRequestId 再查：模拟查到已有记录
        SeckillRecord existing = new SeckillRecord();
        existing.setStatus(1);
        when(recordMapper.selectList(any())).thenReturn(List.of(), List.of(existing));

        SeckillResultVO result = service.deduct(1L, 100L, "req-005");

        verify(valueOps).increment(anyString(), org.mockito.ArgumentMatchers.eq(1L));  // 库存回补
        verify(redis.opsForSet()).remove(anyString(), anyString());                      // 移除用户标记
        assertThat(result.getStatus()).isEqualTo(1);
    }

    @Test
    @DisplayName("活动未开始 / 已结束：拒绝抢购")
    void windowValidation() {
        activity.setStartTime(LocalDateTime.now().plusHours(1));
        assertThatThrownBy(() -> service.deduct(1L, 100L, "req-006"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.SECKILL_NOT_STARTED.getCode());

        activity.setStartTime(LocalDateTime.now().minusHours(2));
        activity.setEndTime(LocalDateTime.now().minusHours(1));
        assertThatThrownBy(() -> service.deduct(1L, 100L, "req-007"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.SECKILL_ENDED.getCode());

        verify(redis, never()).execute(any(), anyList(), any());
    }

    @Test
    @DisplayName("请求号为空：拒绝，不碰 Redis")
    void blankRequestIdRejected() {
        assertThatThrownBy(() -> service.deduct(1L, 100L, "  "))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.SECKILL_REQUEST_INVALID.getCode());
        verify(redis, never()).execute(any(), anyList(), any());
    }

    @Test
    @DisplayName("查询无结果：返回 status=0 表示未参与")
    void queryNoResult() {
        when(recordMapper.selectOne(any())).thenReturn(null);
        SeckillResultVO result = service.queryResult(1L, 100L);
        assertThat(result.getStatus()).isEqualTo(0);
    }
}
