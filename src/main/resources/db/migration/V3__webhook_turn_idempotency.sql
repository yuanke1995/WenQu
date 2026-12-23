-- V3：轮终 webhook 幂等键（租户 + turn_id + event）。
-- run.finished 走 c_ai_webhook_delivery.run_id 的唯一键 uk_wh_run_id；轮终回调 turn_id 此前无唯一约束，
-- 重复终态事件/重试扫描并发会重复投递。先清理历史重复（同键保留最早一条），再加唯一键。

DELETE d FROM c_ai_webhook_delivery d
JOIN c_ai_webhook_delivery k
  ON k.tenant_id = d.tenant_id
 AND k.turn_id = d.turn_id
 AND k.event = d.event
 AND (k.create_time < d.create_time OR (k.create_time = d.create_time AND k.id < d.id))
WHERE d.turn_id IS NOT NULL;

ALTER TABLE `c_ai_webhook_delivery`
    ADD UNIQUE KEY `uk_wh_turn_event` (`tenant_id`, `turn_id`, `event`);
