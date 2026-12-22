package com.wenqu.ai.service.eval;

import org.springframework.stereotype.Component;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.service.agents.AgentService;
import lombok.RequiredArgsConstructor;

/**
 * 智能体评测的访问控制：可读/可管理校验。评测不改智能体，能读就能评；只有保存前检查走 manageable。
 * 从 {@link AgentEvalService} 拆出，供各评测子协作者共用同一套 404/403 口径。
 */
@Component
@RequiredArgsConstructor
class AgentEvalAccess {

    private final AgentService agentService;

    Agent mustReadable(String agentId) {
        // 评测不改智能体，能读就能评；停用的智能体仍要能建评测集/跑回归（验证后再启用），故不看启停
        Agent a = agentService.findReadable(agentId);
        if (a == null){ throw new BizException(404, "智能体不存在或对当前用户不可见"); }
        return a;
    }

    Agent mustManageable(String agentId) {
        Agent a = mustReadable(agentId);
        if (!agentService.manageable(a)) {
            throw new BizException(403, "仅可管理自己创建或被授权管理的智能体");
        }
        return a;
    }
}
