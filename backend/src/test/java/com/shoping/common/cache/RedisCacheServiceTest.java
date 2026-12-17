package com.shoping.common.cache;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 缓存降级与熔断测试：验证「Redis 挂了业务无感」不是口号，而是有断言兜底。
 * 全程 mock StringRedisTemplate，不连真实 Redis。
 */
@ExtendWith(MockitoExtension.class)
class RedisCacheServiceTest {

    @Mock
    private StringRedisTemplate redis;
    @Mock
    private ValueOperations<String, String> valueOps;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private CacheProperties properties;
    private RedisCacheService service;

    private static final TypeReference<String> STRING_TYPE = new TypeReference<>() {};

    @BeforeEach
    void setUp() {
        properties = new CacheProperties();          // 默认 enabled=true, failRetrySeconds=30
        service = new RedisCacheService(redis, objectMapper, properties);
    }

    private void mockValueOps() {
        when(redis.opsForValue()).thenReturn(valueOps);
    }

    @Test
    @DisplayName("Redis 读抛异常时降级回源，仍返回 loader 的数据")
    void readFailureFallsBackToLoader() {
        mockValueOps();
        when(valueOps.get(anyString())).thenThrow(new RuntimeException("Redis 连接断了"));

        String result = service.remember("product:1", Duration.ofSeconds(60), STRING_TYPE,
                () -> "从数据库查到的商品");

        assertThat(result).isEqualTo("从数据库查到的商品");
    }

    @Test
    @DisplayName("Redis 写抛异常时不影响返回值，业务无感")
    void writeFailureDoesNotBreakResult() {
        mockValueOps();
        when(valueOps.get(anyString())).thenReturn(null);          // 未命中
        doThrow(new RuntimeException("写入失败"))
                .when(valueOps).set(anyString(), anyString(), any(Duration.class));

        String result = service.remember("product:2", Duration.ofSeconds(60), STRING_TYPE,
                () -> "回源结果");

        assertThat(result).isEqualTo("回源结果");
    }

    @Test
    @DisplayName("读失败触发熔断后，available 变 false 且不再访问 Redis")
    void circuitBreakerStopsRedisCalls() {
        mockValueOps();
        when(valueOps.get(anyString())).thenThrow(new RuntimeException("Redis 挂了"));

        // 第一次：读失败 → 触发熔断
        service.remember("product:3", Duration.ofSeconds(60), STRING_TYPE, () -> "数据A");
        assertThat(service.available()).isFalse();

        // 熔断后：直接回源，不再调 Redis
        String result = service.remember("product:4", Duration.ofSeconds(60), STRING_TYPE, () -> "数据B");

        assertThat(result).isEqualTo("数据B");
        verify(valueOps, times(1)).get(anyString());   // 只有第一次尝试读，之后全跳过
    }

    @Test
    @DisplayName("熔断窗口过去后 available 恢复 true")
    void circuitRecoversAfterWindow() throws Exception {
        mockValueOps();
        when(valueOps.get(anyString())).thenThrow(new RuntimeException("Redis 挂了"));

        service.remember("product:6", Duration.ofSeconds(60), STRING_TYPE, () -> "数据");
        assertThat(service.available()).isFalse();

        // 熔断时间戳是私有字段，直接改到过去，模拟 30 秒已过（避免 sleep 拖慢测试）
        Field f = RedisCacheService.class.getDeclaredField("retryAt");
        f.setAccessible(true);
        ((AtomicLong) f.get(service)).set(System.currentTimeMillis() - 1000L);

        assertThat(service.available()).isTrue();
    }

    @Test
    @DisplayName("缓存开关关闭时完全不碰 Redis，直接回源")
    void disabledCacheSkipsRedisEntirely() {
        properties.setEnabled(false);

        String result = service.remember("product:5", Duration.ofSeconds(60), STRING_TYPE, () -> "直查数据库");

        assertThat(result).isEqualTo("直查数据库");
        verify(redis, never()).opsForValue();
    }
}
