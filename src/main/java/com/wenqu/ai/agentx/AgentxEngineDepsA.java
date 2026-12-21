package com.wenqu.ai.agentx;

import com.wenqu.ai.agent.team.AgentTeamService;
import com.wenqu.ai.config.AppProperties;
import com.wenqu.ai.service.ArtifactService;
import com.wenqu.ai.service.ChatAttachmentService;
import com.wenqu.ai.service.ConfigService;
import com.wenqu.ai.service.KeywordExtractor;
import com.wenqu.ai.service.ModelRegistryService;
import com.wenqu.ai.service.SandboxService;
import com.wenqu.ai.service.SessionService;
import com.wenqu.ai.service.UserImageService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 框架引擎构造依赖（第一组）：基础模型配置、会话与附件、产物与沙盒。
 * <p>把 {@code AgentscopeChatEngine} 的构造参数按领域分组持有，避免装配层单类引用过多类型。
 */
@Component
@RequiredArgsConstructor
public class AgentxEngineDepsA {

    private final ModelRegistryService modelRegistry;
    private final ConfigService configService;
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
