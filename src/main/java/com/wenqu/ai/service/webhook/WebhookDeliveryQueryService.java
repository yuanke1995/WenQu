package com.wenqu.ai.service.webhook;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.AgentMapper;
import com.wenqu.ai.mapper.WebhookDeliveryMapper;
import com.wenqu.ai.model.WebhookDelivery;
import com.wenqu.ai.vo.webhook.WebhookDeliveryVo;
import com.wenqu.ai.service.agents.AgentAccessGuard;
import lombok.RequiredArgsConstructor;

/**
 * 投递记录查询与手动重发。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class WebhookDeliveryQueryService {

    private final WebhookDeliveryMapper deliveryMapper;
    private final WebhookEventPublisher publisher;
    private final AgentAccessGuard accessGuard;
    private final AgentMapper agentMapper;

    /** 投递查询条件 */
    public record Query(String subId, String status, String event, String keyword, int limit) {
    }

    /** 投递列表；按创建时间倒序 */
    public List<WebhookDelivery> list(String agentId, Query query) {
        accessGuard.ensureManageable(agentMapper.selectById(agentId));
        LambdaQueryWrapper<WebhookDelivery> q = new LambdaQueryWrapper<WebhookDelivery>()
                .eq(WebhookDelivery::getAgentId, agentId)
                .orderByDesc(WebhookDelivery::getCreateTime)
                .last("LIMIT " + Math.min(200, Math.max(1, query.limit())));
        if (notBlank(query.subId())){ q.eq(WebhookDelivery::getSubscriptionId, query.subId()); }
        if (notBlank(query.status())){ q.eq(WebhookDelivery::getStatus, query.status()); }
        if (notBlank(query.event())){ q.eq(WebhookDelivery::getEvent, query.event()); }
        if (notBlank(query.keyword())) {
            q.and(w -> w.like(WebhookDelivery::getTurnId, query.keyword())
                    .or().like(WebhookDelivery::getRunId, query.keyword())
                    .or().like(WebhookDelivery::getId, query.keyword()));
        }
        return deliveryMapper.selectList(q);
    }

    /** 投递详情 + 尝试时间线摘要 */
    public Map<String, Object> detail(String agentId, String deliveryId) {
        accessGuard.ensureManageable(agentMapper.selectById(agentId));
        WebhookDelivery row = deliveryMapper.selectById(deliveryId);
        if (row == null || !agentId.equals(row.getAgentId())){ return null; }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("delivery", row);
        List<Map<String, Object>> attempts = new ArrayList<>();
        int total = row.getAttempts() == null ? 0 : row.getAttempts();
        for (int i = 1; i <= total; i++) {
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("attempt", i);
            a.put("status", i == total ? row.getLastStatus() : null);
            a.put("error", i == total ? row.getLastError() : null);
            a.put("durationMs", i == total ? row.getDurationMs() : null);
            attempts.add(a);
        }
        out.put("attempts", attempts);
        return out;
    }

    /** 手动重发：终态行重置为 pending、attempts 归零重计 */
    public WebhookDelivery resend(String agentId, String deliveryId) {
        accessGuard.ensureManageable(agentMapper.selectById(agentId));
        WebhookDelivery row = deliveryMapper.selectById(deliveryId);
        if (row == null || !agentId.equals(row.getAgentId())){
            throw new BizException(404, "投递记录不存在");
        }
        if (WebhookDelivery.STATUS_PENDING.equals(row.getStatus())
                || WebhookDelivery.STATUS_SENDING.equals(row.getStatus())){
            throw new BizException("该条正在投递中，无需重发");
        }
        deliveryMapper.update(null, new LambdaUpdateWrapper<WebhookDelivery>()
                .eq(WebhookDelivery::getId, deliveryId)
                .set(WebhookDelivery::getStatus, WebhookDelivery.STATUS_PENDING)
                .set(WebhookDelivery::getAttempts, 0)
                .set(WebhookDelivery::getNextRetryAt, LocalDateTime.now())
                .set(WebhookDelivery::getFinishTime, null)
                .set(WebhookDelivery::getLastError, null)
                .set(WebhookDelivery::getClaimedBy, null)
                .set(WebhookDelivery::getLeaseUntil, null));
        return deliveryMapper.selectById(deliveryId);
    }

    public List<WebhookDeliveryVo> listVos(String agentId, Query query) {
        return list(agentId, query).stream().map(WebhookDeliveryVo::from).toList();
    }

    public WebhookDeliveryVo toVo(WebhookDelivery d) {
        return WebhookDeliveryVo.from(d);
    }

    public com.wenqu.ai.vo.webhook.WebhookDeliveryDetailVo detailVo(String agentId, String deliveryId) {
        var detail = detail(agentId, deliveryId);
        if (detail == null){ return null; }
        @SuppressWarnings("unchecked")
        WebhookDelivery row = (WebhookDelivery) detail.get("delivery");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> attempts = (List<Map<String, Object>>) detail.get("attempts");
        List<com.wenqu.ai.vo.webhook.WebhookDeliveryDetailVo.WebhookAttemptVo> vos = attempts.stream().map(a ->
                new com.wenqu.ai.vo.webhook.WebhookDeliveryDetailVo.WebhookAttemptVo(
                        ((Number) a.get("attempt")).intValue(),
                        (Integer) a.get("status"),
                        (String) a.get("error"),
                        (Integer) a.get("durationMs"))).toList();
        return new com.wenqu.ai.vo.webhook.WebhookDeliveryDetailVo(toVo(row), vos);
    }

    /** 近 24 小时送达与待重试统计（供健康概览） */
    public record DeliveryStats(long success24h, long total24h, int pending) {
    }

    public DeliveryStats stats(String agentId, LocalDateTime since) {
        List<WebhookDelivery> recent = deliveryMapper.selectList(new LambdaQueryWrapper<WebhookDelivery>()
                .eq(WebhookDelivery::getAgentId, agentId)
                .ge(WebhookDelivery::getCreateTime, since));
        long ok = recent.stream().filter(d -> WebhookDelivery.STATUS_SUCCESS.equals(d.getStatus())).count();
        int pending = Math.toIntExact(deliveryMapper.selectCount(new LambdaQueryWrapper<WebhookDelivery>()
                .eq(WebhookDelivery::getAgentId, agentId)
                .eq(WebhookDelivery::getStatus, WebhookDelivery.STATUS_PENDING)));
        return new DeliveryStats(ok, recent.size(), pending);
    }

    /** 最近 N 条（外部回调整页概览用） */
    public List<WebhookDelivery> recent(String agentId, int limit) {
        return list(agentId, new Query(null, null, null, null, limit));
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    /** 事件目录（由发布器单源提供） */
    public List<String> eventCatalog() {
        return publisher.ALL_EVENTS;
    }
}
