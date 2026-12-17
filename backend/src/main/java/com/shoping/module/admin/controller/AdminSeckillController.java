package com.shoping.module.admin.controller;

import com.shoping.common.result.Result;
import com.shoping.module.seckill.entity.SeckillActivity;
import com.shoping.module.seckill.service.SeckillService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 管理端 - 秒杀活动配置与库存预热
 */
@RestController
@RequestMapping("/api/admin/seckill")
@RequiredArgsConstructor
public class AdminSeckillController {

    private final SeckillService seckillService;

    @GetMapping
    public Result<List<SeckillActivity>> list() {
        return Result.ok(seckillService.listActivities());
    }

    @PostMapping
    public Result<SeckillActivity> create(
            @RequestParam Long skuId,
            @RequestParam BigDecimal seckillPrice,
            @RequestParam int totalStock,
            @RequestParam @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime startTime,
            @RequestParam @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime endTime,
            @RequestParam(defaultValue = "1") int perUserLimit) {
        return Result.ok(seckillService.create(skuId, seckillPrice, totalStock,
                startTime, endTime, perUserLimit));
    }

    /** 预热库存到 Redis：活动开始前点一次，或 Redis 重启后补预热 */
    @PostMapping("/{id}/warm-up")
    public Result<Void> warmUp(@PathVariable Long id) {
        seckillService.warmUp(id);
        return Result.ok();
    }
}
