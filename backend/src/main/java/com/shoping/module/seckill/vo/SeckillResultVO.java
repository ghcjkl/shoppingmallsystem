package com.shoping.module.seckill.vo;

import lombok.AllArgsConstructor;
import lombok.Data;

@Data
@AllArgsConstructor
public class SeckillResultVO {
    /** 1 预扣成功（待下单） 2 已下单 */
    private Integer status;
    /** 预扣后剩余库存（-1 表示未查询） */
    private Integer remainingStock;
    /** 下单成功后才有值，当前阶段为 null */
    private Long orderId;
}
