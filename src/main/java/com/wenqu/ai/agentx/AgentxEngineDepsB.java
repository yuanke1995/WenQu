package com.wenqu.ai.agentx;

import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.context.CitationIntegrityService;
import com.wenqu.ai.agent.subagent.SubAgentConsultService;
import com.wenqu.ai.agent.tool.ToolRegistry;
import com.wenqu.ai.service.org.OrgService;
import com.wenqu.ai.service.workspace.WorkspaceFileService;
import com.wenqu.ai.service.workspace.WorkspaceService;
import com.wenqu.ai.service.workspace.WorkspaceTurnChangesService;
import com.wenqu.ai.service.knowledge.QaLogService;
import com.wenqu.ai.service.user.UserConfigService;
import com.wenqu.ai.skill.SkillStatsStore;
import com.wenqu.ai.skill.WenquSkillRepository;
import lombok.RequiredArgsConstructor;

/**
 * 框架引擎构造依赖（第二组）：咨询/引用、项目与技能、组织与用户配置。
 */
@Component
@RequiredArgsConstructor
public class AgentxEngineDepsB {

    private final SubAgentConsultService consultService;
    private final CitationIntegrityService citations;
    private final RedisProperties redisProperties;
    private final QaLogService qaLog;
    private final ToolRegistry toolRegistry;
    private final WorkspaceService projectService;
    private final WorkspaceFileService projectFileService;
    private final WorkspaceTurnChangesService turnChangeService;
    private final WenquSkillRepository skillRepository;
    private final SkillStatsStore skillStatsStore;
    private final OrgService orgService;
    private final UserConfigService userConfigService;

    public SubAgentConsultService consultService() {
        return consultService;
    }

    public CitationIntegrityService citations() {
        return citations;
    }

    public RedisProperties redisProperties() {
        return redisProperties;
    }

    public QaLogService qaLog() {
        return qaLog;
    }

    public ToolRegistry toolRegistry() {
        return toolRegistry;
    }

    public WorkspaceService projectService() {
        return projectService;
    }

    public WorkspaceFileService projectFileService() {
        return projectFileService;
    }

    public WorkspaceTurnChangesService turnChangeService() {
        return turnChangeService;
    }

    public WenquSkillRepository skillRepository() {
        return skillRepository;
    }

    public SkillStatsStore skillStatsStore() {
        return skillStatsStore;
    }

    public OrgService orgService() {
        return orgService;
    }

    public UserConfigService userConfigService() {
        return userConfigService;
    }
}
