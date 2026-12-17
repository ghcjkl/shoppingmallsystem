package com.shoping.module.seckill.controller;

import com.shoping.common.context.AuthContext;
import com.shoping.common.result.Result;
import com.shoping.module.seckill.dto.SeckillRequest;
import com.shoping.module.seckill.service.SeckillService;
import com.shoping.module.seckill.vo.SeckillResultVO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 秒杀接口：抢购与结果查询，均需登录（走用户端鉴权拦截器）。
 */
@RestController
@RequestMapping("/api/seckill")
@RequiredArgsConstructor
public class SeckillController {

    private final SeckillService seckillService;

    @PostMapping("/deduct")
    public Result<SeckillResultVO> deduct(@Valid @RequestBody SeckillRequest request) {
        // 用户身份一律取令牌，避免伪造 userId 替别人抢
        return Result.ok(seckillService.deduct(request.getActivityId(),
                AuthContext.requireUserId(), request.getRequestId()));
    }

    @GetMapping("/result")
    public Result<SeckillResultVO> result(@RequestParam Long activityId) {
        return Result.ok(seckillService.queryResult(activityId, AuthContext.requireUserId()));
    }
}
