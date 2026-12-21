package com.wenqu.ai.service.agents;

import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.agent.chat.AgentTurnOverride;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.AgentMapper;
import com.wenqu.ai.mapper.AgentVersionMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.AgentVersion;
import com.wenqu.ai.service.httptool.HttpToolService;
import com.wenqu.ai.vo.agent.AgentRollbackVo;
import com.wenqu.ai.vo.agent.AgentVersionVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 智能体版本管理、快照、配置回放与差异门禁。
 *
 * <p>从 {@link AgentService} 拆出；版本号/回滚/模板快照/本轮覆盖解析共用这一份口径。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentVersionFacade {

    private final AgentMapper mapper;
    private final AgentVersionMapper versionMapper;
    private final AgentVersionService versionService;
    private final HttpToolService httpToolService;
    private final AgentAccessGuard accessGuard;
    private final PlatformAgentLookup platformAgentLookup;
    private final AgentBindingService agentBindingService;

    /** 版本协作者需要回填的动作（读行、应用配置、归属校验、脱敏）。 */
    private final AgentVersionService.Host versionHost = new AgentVersionService.Host() {
        @Override
        public Agent agentById(String id) {
            return mapper.selectById(id);
        }

        @Override
        public void applyConfig(String agentId, Map<String, Object> cfg, boolean builtin) {
            AgentVersionFacade.this.applyConfig(agentId, cfg, builtin);
        }

        @Override
        public void ensureManageable(Agent a) {
            accessGuard.ensureManageable(a);
        }

        @Override
        public void maskHttpTools(Agent a) {
            AgentVersionFacade.this.maskHttpTools(a);
        }
    };

    /** 版本列表（新→旧）：每版带 config、changes、current、identical。 */
    public List<AgentVersionVo> listVersions(String id) {
        if (AgentService.isPlatformSharedAgent(id)) {
            return com.wenqu.ai.util.TenantContext.as(AgentService.PLATFORM_TENANT,
                    () -> versionService.listVersions(versionHost, id));
        }
        return versionService.listVersions(versionHost, id);
    }

    /** 回滚到指定历史版本：把该版配置重新应用并落一版新快照。 */
    public AgentRollbackVo rollback(String id, int targetVersion) {
        // 平台共享行的名称/用途/提示词随产品固定，历史快照里的身份字段不应被整行写回；
        // 版本列表仍可查看（排查配置漂移），但不提供回滚
        if (AgentService.isPlatformSharedAgent(id)) {
            throw new BizException("平台预置智能体的配置随产品定型，不提供历史回滚");
        }
        return versionService.rollback(versionHost, id, targetVersion);
    }

    /** 落一版快照（best-effort：版本记录失败不影响本次保存本身）。 */
    void snapshot(Agent a, String reason) {
        versionService.snapshot(a, reason);
    }

    /** 配置快照 JSON（{@link AgentVersionService#VERSION_FIELDS} 白名单）——供保存前算改动。 */
    String snapshotJson(Agent a) {
        return versionService.snapshotJson(a);
    }

    void recordVersion(String id, String beforeJson, String reason) {
        versionService.recordVersion(id, beforeJson, reason);
    }

    /**
     * 配置快照 JSON（{@link #VERSION_FIELDS} 白名单）——市场上架「应用模板」用，
     * 与版本回滚同源同口径：模板装到谁名下，就等价于把作者当前的这份配置存成新智能体。
     * <p>HTTP 工具集的鉴权凭据必须摘除后再出模板：密文虽是 JWE，但<b>平台侧持有密钥</b>——
     * 模板装到别人名下后运行期就能拿发布者的凭据去调宿主 API，等于凭据出借。
     * 脱敏后模板携带工具集结构（地址/操作/schema），凭据由安装者自己填。
     */
    public String configJson(Agent a) {
        String json = versionService.snapshotJson(a);
        if (a == null || a.getHttpTools() == null || a.getHttpTools().isBlank()){ return json; }
        try {
            JSONObject o = com.alibaba.fastjson2.JSON.parseObject(json);
            String masked = httpToolService.mask(a.getHttpTools());
            if (masked == null){ o.remove("httpTools"); }
            else { o.put("httpTools", masked); }
            return o.toJSONString();
        } catch (Exception e) {
            log.warn("[AGENT] 市场模板脱敏失败，移除 httpTools: {}", e.getMessage());
            try {
                JSONObject o = com.alibaba.fastjson2.JSON.parseObject(json);
                o.remove("httpTools");
                return o.toJSONString();
            } catch (Exception ignored) {
                return json;
            }
        }
    }

    void deleteVersionsByAgent(String id) {
        versionMapper.delete(new LambdaQueryWrapper<AgentVersion>().eq(AgentVersion::getAgentId, id));
    }

    public Agent resolveForTurn(String agentId, AgentTurnOverride override) {
        Agent current = loadReadableActive(agentId);
        if (current == null){ return null; }
        if (override == null || override.isEmpty()){ return current; }

        Agent view = new Agent();
        org.springframework.beans.BeanUtils.copyProperties(current, view);
        Integer revision = override.revision();
        if (revision != null) {
            AgentVersion row = versionMapper.selectOne(new LambdaQueryWrapper<AgentVersion>()
                    .eq(AgentVersion::getAgentId, agentId)
                    .eq(AgentVersion::getVersion, revision));
            if (row == null){ throw new BizException(404, "智能体版本 v" + revision + " 不存在"); }
            applySnapshotToView(view, versionService.parseConfig(row.getConfig()));
        }
        var knowledge = override.knowledge();
        if (knowledge != null) {
            if (Integer.valueOf(1).equals(view.getIsBuiltin())
                    && (knowledge.hasKbIds() || knowledge.disabled() != null)) {
                throw new BizException("内置智能体的知识范围由平台固定，不能在本轮覆盖");
            }
            knowledge.applyTo(view);
        }
        return view;
    }

    /** 把版本快照的配置字段写进内存视图（与 {@link #applyConfig} 同一份白名单和归一口径，但不写库）。 */
    private void applySnapshotToView(Agent a, Map<String, Object> cfg) {
        boolean builtin = Integer.valueOf(1).equals(a.getIsBuiltin());
        String name = AgentCodecs.raw(cfg.get("name"));
        if (StringUtils.hasText(name)){ a.setName(name); }
        if (builtin) {
            a.setIcon(AgentService.BUILTIN_ICON);
            a.setIsSubagent(0);
        } else {
            a.setIcon(AgentCodecs.raw(cfg.get("icon")));
        }
        a.setDescription(AgentCodecs.raw(cfg.get("description")));
        a.setSystemPrompt(AgentCodecs.raw(cfg.get("systemPrompt")));
        a.setKnowledgeScope(AgentCodecs.raw(cfg.get("knowledgeScope")));
        a.setKnowledgeBaseIds(AgentCodecs.raw(cfg.get("knowledgeBaseIds")));
        a.setKnowledgeTags(AgentCodecs.raw(cfg.get("knowledgeTags")));
        a.setKnowledgeFilter(AgentCodecs.raw(cfg.get("knowledgeFilter")));
        a.setKnowledgeDisabled(AgentCodecs.asInt(cfg.get("knowledgeDisabled")));
        a.setToolKnowledge(AgentCodecs.asInt(cfg.get("toolKnowledge")));
        a.setToolBuiltin(AgentCodecs.asInt(cfg.get("toolBuiltin")));
        a.setToolSkill(AgentCodecs.asInt(cfg.get("toolSkill")));
        a.setToolArtifact(AgentCodecs.asInt(cfg.get("toolArtifact")));
        a.setToolMcp(AgentCodecs.asInt(cfg.get("toolMcp")));
        a.setToolBrowser(AgentCodecs.asInt(cfg.get("toolBrowser")));
        a.setToolWebsearch(AgentCodecs.asInt(cfg.get("toolWebsearch")));
        a.setToolHttp(AgentCodecs.asInt(cfg.get("toolHttp")));
        a.setHttpTools(AgentCodecs.raw(cfg.get("httpTools")));
        a.setToolWorkflow(AgentCodecs.asInt(cfg.get("toolWorkflow")));
        a.setWorkflowTools(AgentCodecs.raw(cfg.get("workflowTools")));
        a.setCallbackUrl(AgentCodecs.raw(cfg.get("callbackUrl")));
        a.setMemoryMode(AgentCodecs.asInt(cfg.get("memoryMode")));
        a.setToolApprovalMode(AgentCodecs.raw(cfg.get("toolApprovalMode")));
        a.setPermissionPreset(AgentCodecs.raw(cfg.get("permissionPreset")));
        a.setToolDeny(AgentCodecs.raw(cfg.get("toolDeny")));
        a.setMaxToolSteps(AgentCodecs.asInt(cfg.get("maxToolSteps")));
        a.setSkills(AgentCodecs.raw(cfg.get("skills")));
        a.setMcps(AgentCodecs.raw(cfg.get("mcps")));
        a.setBuiltinTools(AgentCodecs.raw(cfg.get("builtinTools")));
        if (!builtin){ a.setIsSubagent(AgentCodecs.asInt(cfg.get("isSubagent"))); }
        a.setSubAgentIds(AgentCodecs.raw(cfg.get("subAgentIds")));
        a.setQueryParams(AgentCodecs.raw(cfg.get("queryParams")));
    }

    /** 当前版本号（保存即 +1 的计数口径）：评测运行快照与「有变更未评测」门禁判据的读数出口 */
    public int currentVersionNumber(String agentId) {
        return versionService.currentVersionNumber(agentId);
    }

    /** 当前最新版本快照号（c_ai_agent_version.version；没有快照返回 0）。 */
    public Integer currentRevision(String agentId) {
        return versionService.currentRevision(agentId);
    }

    /**
     * 保存前门禁：待保存 payload 与当前配置的字段级 diff（{@link #VERSION_FIELDS} 白名单）。
     * <p>payload <b>没带的键视为不变</b>（合并在当前快照之上再比）——前端按模式省略字段
     * （内置智能体不带 icon 等）不应被误报成「已修改」。空集合与空值归一
     * （前端 payload 惯带 {@code httpTools: []} 而存量是 null，不归一会每次保存都报一条假变更）。
     * 供评测保存前检查弹窗使用，不落任何数据。</p>
     */
    public List<Map<String, Object>> diffForGate(String agentId, Map<String, Object> payload) {
        Agent a = mapper.selectById(agentId);
        if (a == null){ throw new BizException(404, "智能体不存在"); }
        JSONObject from = (JSONObject) com.alibaba.fastjson2.JSON.parse(versionService.snapshotJson(a));
        JSONObject to = new JSONObject();
        to.putAll(from);
        if (payload != null && !payload.isEmpty()) {
            JSONObject p = (JSONObject) com.alibaba.fastjson2.JSON.toJSON(payload);
            for (String f : AgentVersionService.VERSION_FIELDS.keySet()) {
                if (p.containsKey(f)){ to.put(f, p.get(f)); }
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> c : versionService.diffConfig(from, to)) {
            if (AgentCodecs.isEmptyish(c.get("from")) && AgentCodecs.isEmptyish(c.get("to"))){ continue; }
            out.add(c);
        }
        return out;
    }

    /**
     * 把快照配置写回智能体行：逐列显式 set（含 null——回滚到"未设置"是合法目标，NOT_NULL 策略会漏掉）
     *  <p>内置「问渠」跳过 icon / isSubagent：这两项是身份锁死项，历史快照里可能存着旧值
     *  （本次锁死之前允许改），回滚若照写会把身份字段改回去，而配置页已无入口可纠正。</p>
     */
    private void applyConfig(String agentId, Map<String, Object> cfg, boolean builtin) {
        var uw = new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<Agent>()
                .eq(Agent::getId, agentId);
        String name = AgentCodecs.raw(cfg.get("name"));
        // 名称是 NOT NULL 且内置智能体名称不可变：快照里缺名称时保留现值，不写入 null
        if (StringUtils.hasText(name)){ uw.set(Agent::getName, name); }
        if (builtin) {
            uw.set(Agent::getIcon, AgentService.BUILTIN_ICON).set(Agent::getIsSubagent, 0);
        } else {
            uw.set(Agent::getIcon, AgentCodecs.raw(cfg.get("icon")));
        }
        uw.set(Agent::getDescription, AgentCodecs.raw(cfg.get("description")));
        uw.set(Agent::getSystemPrompt, AgentCodecs.raw(cfg.get("systemPrompt")));
        uw.set(Agent::getCallbackUrl, AgentCodecs.raw(cfg.get("callbackUrl")));
        uw.set(Agent::getMemoryMode, AgentCodecs.asInt(cfg.get("memoryMode")));
        uw.set(Agent::getToolApprovalMode, AgentCodecs.raw(cfg.get("toolApprovalMode")));
        uw.set(Agent::getPermissionPreset, AgentCodecs.raw(cfg.get("permissionPreset")));
        uw.set(Agent::getMaxToolSteps, AgentCodecs.asInt(cfg.get("maxToolSteps")));
        if (!builtin){ uw.set(Agent::getIsSubagent, AgentCodecs.asInt(cfg.get("isSubagent"))); }
        uw.set(Agent::getSubAgentIds, AgentCodecs.raw(cfg.get("subAgentIds")));
        uw.set(Agent::getQueryParams, AgentCodecs.raw(cfg.get("queryParams")));
        uw.set(Agent::getUpdateTime, LocalDateTime.now());
        mapper.update(null, uw);
        // 能力列已退役（V42）：回滚时能力由快照重建到绑定表，与行上的人设/策略分开写
        agentBindingService.syncFromAgent(agentViewOf(agentId, cfg));
    }

    /** 用「行 + 快照里的能力字段」拼一个能力视图（只用于重建绑定，不落库）。 */
    private Agent agentViewOf(String agentId, Map<String, Object> cfg) {
        Agent view = new Agent();
        view.setId(agentId);
        view.setKnowledgeScope(AgentCodecs.raw(cfg.get("knowledgeScope")));
        view.setKnowledgeBaseIds(AgentCodecs.raw(cfg.get("knowledgeBaseIds")));
        view.setKnowledgeTags(AgentCodecs.raw(cfg.get("knowledgeTags")));
        view.setKnowledgeFilter(AgentCodecs.raw(cfg.get("knowledgeFilter")));
        view.setKnowledgeDisabled(AgentCodecs.asInt(cfg.get("knowledgeDisabled")));
        view.setToolKnowledge(AgentCodecs.asInt(cfg.get("toolKnowledge")));
        view.setToolBuiltin(AgentCodecs.asInt(cfg.get("toolBuiltin")));
        view.setToolSkill(AgentCodecs.asInt(cfg.get("toolSkill")));
        view.setToolArtifact(AgentCodecs.asInt(cfg.get("toolArtifact")));
        view.setToolMcp(AgentCodecs.asInt(cfg.get("toolMcp")));
        view.setToolBrowser(AgentCodecs.asInt(cfg.get("toolBrowser")));
        view.setToolWebsearch(AgentCodecs.asInt(cfg.get("toolWebsearch")));
        view.setToolHttp(AgentCodecs.asInt(cfg.get("toolHttp")));
        view.setHttpTools(AgentCodecs.raw(cfg.get("httpTools")));
        view.setToolWorkflow(AgentCodecs.asInt(cfg.get("toolWorkflow")));
        view.setWorkflowTools(AgentCodecs.raw(cfg.get("workflowTools")));
        view.setToolDeny(AgentCodecs.raw(cfg.get("toolDeny")));
        view.setSkills(AgentCodecs.raw(cfg.get("skills")));
        view.setMcps(AgentCodecs.raw(cfg.get("mcps")));
        view.setBuiltinTools(AgentCodecs.raw(cfg.get("builtinTools")));
        return view;
    }

    private Agent loadReadableActive(String id) {
        if (!StringUtils.hasText(id)){ return null; }
        Agent a = mapper.selectById(id);
        if (a == null){ a = platformAgentLookup.find(id); }
        if (a == null){ return null; }
        applyBindings(a);
        return accessGuard.readable(a) && !AgentService.isDisabled(a) ? a : null;
    }

    private void applyBindings(Agent a) {
        if (a == null || agentBindingService == null || !agentBindingService.isBindingRead()){ return; }
        if (AgentService.isPlatformSharedAgent(a)) {
            com.wenqu.ai.util.TenantContext.as(AgentService.PLATFORM_TENANT, () -> agentBindingService.applyTo(a));
        } else {
            agentBindingService.applyTo(a);
        }
    }

    private void maskHttpTools(Agent a) {
        if (a == null || a.getHttpTools() == null){ return; }
        a.setHttpTools(httpToolService.mask(a.getHttpTools()));
    }
}
