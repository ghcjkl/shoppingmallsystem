package com.shoping.module.seckill.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("seckill_record")
public class SeckillRecord {
    private Long id;
    private Long activityId;
    private Long userId;
    private String requestId;
    /** 1 预扣成功 2 已下单 3 失败已回补 */
    private Integer status;
    private LocalDateTime createdAt;
}
