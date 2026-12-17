-- 秒杀活动迁移：给已存在的库加秒杀表（新库直接用 schema.sql，已包含）
-- 可重复执行

CREATE TABLE IF NOT EXISTS seckill_activity (
    id              BIGINT        NOT NULL AUTO_INCREMENT COMMENT '活动 id',
    sku_id          BIGINT        NOT NULL COMMENT '秒杀商品 SKU',
    seckill_price   DECIMAL(10,2) NOT NULL COMMENT '秒杀价（不走商品原价）',
    total_stock     INT           NOT NULL COMMENT '秒杀总库存',
    start_time      DATETIME      NOT NULL COMMENT '开始时间',
    end_time        DATETIME      NOT NULL COMMENT '结束时间',
    status          TINYINT       NOT NULL DEFAULT 0 COMMENT '0未开始 1进行中 2已结束',
    per_user_limit  INT           NOT NULL DEFAULT 1 COMMENT '每人限购数',
    created_at      DATETIME      NOT NULL DEFAULT NOW(),
    PRIMARY KEY (id),
    KEY idx_status_time (status, start_time, end_time)
) ENGINE = InnoDB COMMENT = '秒杀活动';

CREATE TABLE IF NOT EXISTS seckill_record (
    id              BIGINT       NOT NULL AUTO_INCREMENT COMMENT '记录 id',
    activity_id     BIGINT       NOT NULL COMMENT '活动 id',
    user_id         BIGINT       NOT NULL COMMENT '抢购用户',
    request_id      VARCHAR(64)  NOT NULL COMMENT '客户端请求号，用于幂等',
    status          TINYINT      NOT NULL COMMENT '1预扣成功 2已下单 3失败已回补',
    created_at      DATETIME     NOT NULL DEFAULT NOW(),
    PRIMARY KEY (id),
    UNIQUE KEY uk_activity_user (activity_id, user_id) COMMENT '一人一单，Redis Set 之外的 DB 兜底',
    UNIQUE KEY uk_request (request_id) COMMENT '同一请求只处理一次',
    KEY idx_activity_status (activity_id, status)
) ENGINE = InnoDB COMMENT = '秒杀抢购记录';
