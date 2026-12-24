package com.wenqu.ai.agentx;

import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.team.AgentTeamService;
import com.wenqu.ai.config.AppProperties;
import com.wenqu.ai.service.agents.ArtifactService;
import com.wenqu.ai.service.chat.ChatAttachmentService;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.knowledge.KeywordExtractor;
import com.wenqu.ai.service.model.ModelRegistryService;
import com.wenqu.ai.service.sandbox.SandboxService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.user.UserImageService;
import lombok.RequiredArgsConstructor;

/**
 * 框架引擎构造依赖（第一组）：基础模型配置、会话与附件、产物与沙盒。
 * <p>把 {@code AgentscopeChatEngine} 的构造参数按领域分组持有，避免装配层单类引用过多类型。
 */
@Component
@RequiredArgsConstructor
public class AgentxEngineDepsA {

    private final ModelRegistryService modelRegistry;
    private final ConfigService configService;
    private final org.springframework.core.env.Environment environment;
    private final AppProperties properties;
    private final WenquAgentxTools tools;
    private final FrameworkSessions sessions;
    private final SessionService sessionService;
    private final AgentTeamService teamService;
    private final ChatAttachmentService attachments;
    private final UserImageService userImages;
    private final KeywordExtractor keywordExtractor;
    private final ArtifactService artifactService;
    private final SandboxService sandboxService;

    public ModelRegistryService modelRegistry() {
        return modelRegistry;
    }

    public ConfigService configService() {
        return configService;
    }

    public org.springframework.core.env.Environment environment() {
        return environment;
    }

    public AppProperties properties() {
        return properties;
    }

    public WenquAgentxTools tools() {
        return tools;
    }

    public FrameworkSessions sessions() {
        return sessions;
    }

    public SessionService sessionService() {
        return sessionService;
    }

    public AgentTeamService teamService() {
        return teamService;
    }

    public ChatAttachmentService attachments() {
        return attachments;
    }

    public UserImageService userImages() {
        return userImages;
    }

    public KeywordExtractor keywordExtractor() {
        return keywordExtractor;
    }

    public ArtifactService artifactService() {
        return artifactService;
    }

    public SandboxService sandboxService() {
        return sandboxService;
    }
}
