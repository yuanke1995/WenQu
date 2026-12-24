-- V7：插话队列幂等入队（同会话同用户同内容在同一轮只保留一条待发/已送出项）。
-- 现象：生成中按一次 Enter 会在输入框上方出现两颗相同插话气泡、模型听两遍。
-- 根因：前端 stageSteer 与 sendSteer 并发 POST /chat/steer/queue，后端 SteerQueueService.enqueue
-- 每次 UUID 新建 PENDING 行，无幂等约束；两条均由 drain 送达。
-- 口径：PENDING/STEERED/APPLIED 为「已受理」生命周期，DROPPED 为丢弃（允许同文重发）。
-- 先清理全部历史重复（同键保留最早一条，DROPPED 行也参与去重），再加唯一索引。

DELETE d FROM c_ai_steer_item d
JOIN c_ai_steer_item k
  ON k.tenant_id = d.tenant_id
 AND k.session_id = d.session_id
 AND k.user_id = d.user_id
 AND k.text <=> d.text
 AND k.status = d.status
 AND (k.created_at < d.created_at OR (k.created_at = d.created_at AND k.id < d.id));

ALTER TABLE `c_ai_steer_item`
    ADD UNIQUE KEY `uk_steer_active_dedup`
        (`tenant_id`, `session_id`, `user_id`, `text`(255), `status`);
