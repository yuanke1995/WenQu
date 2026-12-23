package com.wenqu.ai.service.agents;

import java.util.List;
import java.util.Set;
import java.util.HashSet;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.AgentBindingMapper;
import com.wenqu.ai.mapper.AgentMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.AgentBinding;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 能力绑定的读写门面（双写期与切读期共用）。
 * <p>开关 {@code wenqu.agent.binding-read} 控制读侧来源：
 * {@code false}（默认）= 读旧列、绑定表只做双写影子；{@code true} = 读绑定表。
 * 这样迁移可以分两步上线：先跑一段时间双写并核对差异，再切读，最后删列。
 * <p>写侧永远双写：旧列与绑定表同时更新，任何一步失败都回滚整笔（由调用方事务保证）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentBindingService {

    private final AgentBindingMapper bindingMapper;
    private final AgentMapper agentMapper;

    /** 读侧是否以绑定表为准。V42 删列后旧列已不存在，默认 true；保留开关便于回滚到旧版本。 */
    @Value("${wenqu.agent.binding-read:true}")
    private boolean bindingRead;

    public boolean isBindingRead() {
        return bindingRead;
    }

    /**
     * 引用了某知识库的智能体 ID（按绑定表查，不依赖能力列）。
     * <p>知识库删除/归档要摘引用；迁移收尾删掉能力列后，LIKE 列的写法会静默失效，
     * 所以查询入口统一在这里。
     */
    public java.util.List<String> agentIdsReferencingKnowledge(String kbId) {
        if (kbId == null || kbId.isBlank()){ return java.util.List.of(); }
        java.util.List<String> out = new java.util.ArrayList<>();
        java.util.List<AgentBinding> rows = bindingMapper.selectList(new LambdaQueryWrapper<AgentBinding>()
                .eq(AgentBinding::getCapability, AgentBindingCodec.CAP_KNOWLEDGE));
        for (AgentBinding b : rows) {
            String cfg = b.getConfig();
            if (cfg == null || cfg.isBlank()){ continue; }
            if (cfg.contains("\"" + kbId + "\"") || cfg.contains(kbId)) {
                if (!out.contains(b.getAgentId())){ out.add(b.getAgentId()); }
            }
        }
        return out;
    }

    /**
     * 知识库删除后同步摘除各智能体对它的引用（绑定的读写都收口在本门面，外部不再直接改 Agent 表）。
     * <p>能力绑定的权威存储是 {@code c_ai_agent_binding}：按绑定表找候选，再走 Agent 行的能力视图改写
     * 并双写回去。不直接 LIKE 能力列——列在迁移收尾阶段会被删除，依赖它的查询会在那之后静默失效。
     */
    public void removeKnowledgeReference(String kbId) {
        if (kbId == null || kbId.isBlank()){ return; }
        for (String agentId : agentIdsReferencingKnowledge(kbId)) {
            Agent a = agentMapper.selectById(agentId);
            if (a == null){ continue; }
            applyTo(a);
            Set<String> ids = splitIds(a.getKnowledgeBaseIds());
            if (!ids.remove(kbId)){ continue; }
            a.setKnowledgeBaseIds(ids.isEmpty() ? null : String.join(",", ids));
            agentMapper.updateById(a);
            syncFromAgent(a);
            log.info("[KB] 智能体 {}（{}）已摘除对已删除知识库 {} 的引用", a.getId(), a.getName(), kbId);
        }
    }

    private static Set<String> splitIds(String csv) {
        Set<String> s = new HashSet<>();
        if (csv == null || csv.isBlank()){ return s; }
        for (String p : csv.split(",")) {
            String t = p.trim();
            if (!t.isEmpty()){ s.add(t); }
        }
        return s;
    }

    /** 某智能体的全部绑定（按能力名稳定排序，便于对比与测试）。 */
    public List<AgentBinding> listOf(String agentId) {
        if (agentId == null || agentId.isBlank()){ return List.of(); }
        return bindingMapper.selectList(new LambdaQueryWrapper<AgentBinding>()
                .eq(AgentBinding::getAgentId, agentId)
                .orderByAsc(AgentBinding::getCapability));
    }

    /**
     * 用 Agent 行的能力列覆盖绑定表（全量替换语义）。
     * <p>全量替换而不是逐条 merge：保存是「整份配置」语义，残留的旧绑定会让「取消某个能力」
     * 在读侧切表后又冒出来。
     */
    public void syncFromAgent(Agent agent) {
        if (agent == null || agent.getId() == null){ return; }
        List<AgentBinding> rows = AgentBindingCodec.fromAgent(agent);
        bindingMapper.delete(new LambdaQueryWrapper<AgentBinding>()
                .eq(AgentBinding::getAgentId, agent.getId()));
        for (AgentBinding b : rows) {
            bindingMapper.insert(b);
        }
    }

    /** 读侧：把绑定表覆盖到 Agent 视图上（切读开关为 true 时由 AgentService 调用）。 */
    public void applyTo(Agent agent) {
        if (agent == null || agent.getId() == null){ return; }
        AgentBindingCodec.applyTo(agent, listOf(agent.getId()));
    }

    /**
     * 双写一致性核对：返回旧列与绑定表的差异描述（空串=一致）。
     * <p>双写期用它做灰度校验与测试断言；切读前必须连续一致。
     */
    public String diff(Agent agent) {
        if (agent == null || agent.getId() == null){ return "agent is null"; }
        Agent fromColumns = new Agent();
        fromColumns.setId(agent.getId());
        copyCapabilities(agent, fromColumns);
        Agent fromBindings = new Agent();
        fromBindings.setId(agent.getId());
        AgentBindingCodec.applyTo(fromBindings, listOf(agent.getId()));
        String a = AgentBindingCodec.fingerprint(fromColumns);
        String b = AgentBindingCodec.fingerprint(fromBindings);
        return a.equals(b) ? "" : "columns=" + a + " bindings=" + b;
    }

    /** 只拷贝能力列（不碰身份/人设/策略），用于对比。 */
    private static void copyCapabilities(Agent from, Agent to) {
        to.setToolKnowledge(from.getToolKnowledge());
        to.setToolSkill(from.getToolSkill());
        to.setToolMcp(from.getToolMcp());
        to.setToolHttp(from.getToolHttp());
        to.setToolWorkflow(from.getToolWorkflow());
        to.setToolBuiltin(from.getToolBuiltin());
        to.setToolArtifact(from.getToolArtifact());
        to.setToolBrowser(from.getToolBrowser());
        to.setToolWebsearch(from.getToolWebsearch());
        to.setToolDeny(from.getToolDeny());
        to.setSkills(from.getSkills());
        to.setMcps(from.getMcps());
        to.setBuiltinTools(from.getBuiltinTools());
        to.setHttpTools(from.getHttpTools());
        to.setWorkflowTools(from.getWorkflowTools());
        to.setKnowledgeBaseIds(from.getKnowledgeBaseIds());
        to.setKnowledgeTags(from.getKnowledgeTags());
        to.setKnowledgeFilter(from.getKnowledgeFilter());
        to.setKnowledgeScope(from.getKnowledgeScope());
        to.setKnowledgeDisabled(from.getKnowledgeDisabled());
    }
}
