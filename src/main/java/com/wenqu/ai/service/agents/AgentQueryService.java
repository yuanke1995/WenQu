package com.wenqu.ai.service.agents;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.AgentShare;
import com.wenqu.ai.service.AgentService;
import com.wenqu.ai.service.AgentShareService;
import com.wenqu.ai.service.ToolInventoryService;
import com.wenqu.ai.agent.permission.PermissionPolicyResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 智能体只读查询：列表（可管理/已发布/停用可见性）、可用/可咨询/可委派清单、
 * 配置默认值、工具名册与权限档位名册。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class AgentQueryService {

    private final AgentService agentService;
    private final AgentShareService agentShareService;
    private final ToolInventoryService toolInventoryService;
    private final PermissionPolicyResolver permissionPolicyResolver;

    public ResultJson list() {
        List<Agent> agents = agentService.list();
        for (Agent a : agents) {
            a.setManageable(agentService.manageable(a) ? 1 : 0);
        }
        // 发布状态整页一次 in 回填（c_ai_agent_share：行存在且 enabled=1 才算发布中；停用/撤销都不算）
        Set<String> publishedIds = new HashSet<>();
        for (AgentShare s : agentShareService.listByAgents(agents.stream().map(Agent::getId).toList())) {
            if (s.getEnabled() != null && s.getEnabled() == 1) {
                publishedIds.add(s.getAgentId());
            }
        }
        for (Agent a : agents) {
            a.setPublished(publishedIds.contains(a.getId()) ? 1 : 0);
        }
        // 停用行只对可管理者露出（否则没人能把它启用回来）；普通用户按「列表隐藏」口径看不到
        agents = agents.stream().filter(agentService::readable)
                .filter(a -> !AgentService.isDisabled(a) || Integer.valueOf(1).equals(a.getManageable()))
                .toList();
        return ResultJson.ok(agents);
    }

    public ResultJson available() {
        return ResultJson.ok(agentService.available());
    }

    public ResultJson consultable() {
        return ResultJson.ok(agentService.consultable());
    }

    public ResultJson subAgents() {
        return ResultJson.ok(agentService.subAgents());
    }

    public ResultJson configDefaults() {
        return ResultJson.ok(agentService.configDefaults());
    }

    public ResultJson toolCatalog() {
        return ResultJson.ok(toolInventoryService.agentCatalog());
    }

    public ResultJson permissionPresets() {
        return ResultJson.ok(permissionPolicyResolver.catalog());
    }
}
