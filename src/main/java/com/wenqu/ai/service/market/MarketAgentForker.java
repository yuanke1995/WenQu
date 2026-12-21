package com.wenqu.ai.service.market;

import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.mapper.UserMcpMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.model.User;
import com.wenqu.ai.model.UserMcp;
import com.wenqu.ai.skill.UserSkillStore;
import lombok.RequiredArgsConstructor;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import com.wenqu.ai.service.agents.AgentService;
import com.wenqu.ai.service.knowledge.ResourceVisibilityService;
import com.wenqu.ai.service.user.UserRoleService;

/**
 * 应用模板安装时的智能体 fork：按安装人权限裁剪知识库/MCP/技能引用并逐项写 warnings。
 * 从 {@link MarketService} 拆出，安装流程只负责编排。
 */
@RequiredArgsConstructor
class MarketAgentForker {

    private final AgentService agentService;
    private final KnowledgeBaseMapper kbMapper;
    private final UserMcpMapper userMcpMapper;
    private final UserSkillStore skillStore;
    private final ResourceVisibilityService visibility;
    private final UserRoleService userRoleService;
    private final UserMapper userMapper;

    /**
     * 应用模板 → 安装人自己的新智能体：引用按安装人权限裁剪、逐项写进 warnings——
     * 装完的东西必须「在这台机器上真的能跑」，而不是带着一串断链引用静默降级。
     */
    Agent forkAgent(String uid, JSONObject payload, List<String> warnings) {
        JSONObject cfg = payload.getJSONObject("agent");
        if (cfg == null || cfg.isEmpty()){ throw new BizException("物品包损坏（缺少智能体配置），请联系作者重新上架"); }
        filterKnowledgeBases(uid, cfg, warnings);
        filterMcps(uid, cfg, warnings);
        warnMissingSkills(uid, cfg, warnings);
        // 快照键与 AgentService.create(toEntity) 的 body 口径一致；权限档位原样保留——
        // 超出平台上限时运行时钳制（与作者本人跑起来的行为一致，见 PermissionPolicyResolver）
        return agentService.create(cfg);
    }

    /** 知识库：装的人可读才保留；全数不可见时清空（=回落默认知识库，见 c_ai_agent.knowledge_base_ids 语义） */
    private void filterKnowledgeBases(String uid, JSONObject cfg, List<String> warnings) {
        String kbIds = MarketCodecs.str(cfg, "knowledgeBaseIds");
        if (kbIds == null || kbIds.isBlank()){ return; }
        List<String> keep = new ArrayList<>();
        List<String> dropped = new ArrayList<>();
        ResourceVisibilityService.Principal p = principalOf(uid);
        for (String kbId : MarketCodecs.splitCsv(kbIds)) {
            KnowledgeBase kb = kbMapper.selectById(kbId);
            if (kb != null && visibility.canReadBuiltinKb(p, kb.getBuiltin(), kb.getCreatedBy())) {
                keep.add(kbId);
            } else {
                dropped.add(kb != null ? kb.getName() : kbId);
            }
        }
        if (!dropped.isEmpty()) {
            warnings.add("知识库未保留（无权限或已删除）：" + String.join("、", dropped)
                    + (keep.isEmpty() ? "；检索范围已回落默认知识库" : ""));
        }
        cfg.put("knowledgeBaseIds", keep.isEmpty() ? null : String.join(",", keep));
    }

    /** MCP：装的人登记过同名 Server 才保留（MCP 配置按用户隔离，引用断链不如明确剔除） */
    private void filterMcps(String uid, JSONObject cfg, List<String> warnings) {
        String mcps = MarketCodecs.str(cfg, "mcps");
        if (mcps == null || mcps.isBlank()){ return; }
        Set<String> mine = userMcpMapper.selectList(new LambdaQueryWrapper<UserMcp>()
                        .eq(UserMcp::getUid, uid))
                .stream().map(UserMcp::getName).collect(Collectors.toSet());
        List<String> keep = new ArrayList<>();
        List<String> dropped = new ArrayList<>();
        for (String n : MarketCodecs.splitCsv(mcps)) {
            if (mine.contains(n)){ keep.add(n); }
            else { dropped.add(n); }
        }
        if (!dropped.isEmpty()) {
            warnings.add("MCP 未保留（你未登记同名 Server）：" + String.join("、", dropped));
        }
        cfg.put("mcps", keep.isEmpty() ? "" : String.join(",", keep));
    }

    /** 技能：引用保留但缺装的提示（技能的获得渠道就是技能市场，装上即生效） */
    private void warnMissingSkills(String uid, JSONObject cfg, List<String> warnings) {
        String skills = MarketCodecs.str(cfg, "skills");
        if (skills == null || skills.isBlank()){ return; }
        Set<String> mine = new LinkedHashSet<>();
        for (UserSkillStore.InstalledSkill s : skillStore.list(uid)){ mine.add(s.name()); }
        List<String> missing = MarketCodecs.splitCsv(skills).stream()
                .filter(n -> !mine.contains(n)).collect(Collectors.toList());
        if (!missing.isEmpty()) {
            warnings.add("技能未安装（装上后引用即生效，可在技能市场找找）：" + String.join("、", missing));
        }
    }

    /** 安装人的身份三元组（KB 可读性判定用；角色取主角色——管理员优先，判定口径一致）。 */
    private ResourceVisibilityService.Principal principalOf(String uid) {
        User u = userMapper.selectById(uid);
        return new ResourceVisibilityService.Principal(uid,
                u == null ? null : u.getDepartmentId(),
                u == null ? "user" : userRoleService.primaryRole(uid));
    }
}
