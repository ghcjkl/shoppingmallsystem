package com.shoping.module.seckill.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class SeckillRequest {
    /** 活动 id */
    @NotNull(message = "活动 id 不能为空")
    private Long activityId;

    /** 客户端生成的请求号（UUID），用于幂等；同一请求重试不会重复抢 */
    @NotNull(message = "请求号不能为空")
    private String requestId;
}
