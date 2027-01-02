package com.wenqu.ai.service.webhook;

import java.time.LocalDateTime;
import org.springframework.stereotype.Component;
import com.wenqu.ai.common.BizException;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.mapper.AgentMapper;
import com.wenqu.ai.mapper.WebhookDeliveryMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.WebhookDelivery;
import com.wenqu.ai.service.agents.AgentAccessGuard;
import com.wenqu.ai.service.ops.AuditService;
import lombok.RequiredArgsConstructor;

/** 外部回调的归属校验与审计收口（避免订阅服务类外耦合超限）。 */
@Component
@RequiredArgsConstructor
public class WebhookAccess {

    private final AgentMapper agentMapper;
    private final AgentAccessGuard accessGuard;
    private final AuditService audit;
    private final WebhookDeliveryMapper deliveryMapper;

    public void ensureManageable(String agentId) {
        Agent a = agentMapper.selectById(agentId);
        if (a == null){ throw new BizException(404, "智能体不存在"); }
        accessGuard.ensureManageable(a);
    }

    public com.wenqu.ai.model.Agent agent(String agentId) {
        return agentMapper.selectById(agentId);
    }

    public AuditService audit() {
        return audit;
    }

    /** 删除订阅时把该订阅的待投行就地耗尽 */
    public void exhaustPending(String subId) {
        deliveryMapper.update(null, new LambdaUpdateWrapper<WebhookDelivery>()
                .eq(WebhookDelivery::getSubscriptionId, subId)
                .eq(WebhookDelivery::getStatus, WebhookDelivery.STATUS_PENDING)
                .set(WebhookDelivery::getStatus, WebhookDelivery.STATUS_EXHAUSTED)
                .set(WebhookDelivery::getLastError, "回调订阅已删除")
                .set(WebhookDelivery::getFinishTime, LocalDateTime.now()));
    }

    /** 恢复订阅时把原有待投行立即排到当前时刻 */
    public void duePending(String subId) {
        deliveryMapper.update(null, new LambdaUpdateWrapper<WebhookDelivery>()
                .eq(WebhookDelivery::getSubscriptionId, subId)
                .eq(WebhookDelivery::getStatus, WebhookDelivery.STATUS_PENDING)
                .set(WebhookDelivery::getNextRetryAt, LocalDateTime.now()));
    }
}
