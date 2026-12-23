package com.wenqu.ai.agentx;

import org.springframework.stereotype.Component;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.service.webhook.AgentWebhookService;
import com.wenqu.ai.service.chat.ChatRunBus;
import com.wenqu.ai.service.chat.SessionLiveHub;
import com.wenqu.ai.service.chat.ChatService;
import com.wenqu.ai.service.goal.GoalService;
import com.wenqu.ai.service.mcp.McpToolLabelService;
import com.wenqu.ai.service.chat.TurnNotifyService;
import com.wenqu.ai.service.ops.UsageLedgerService;
import lombok.RequiredArgsConstructor;

/**
 * 框架引擎构造依赖（第三组）：目标与通知、审计用量、轮模型解析。
 */
@Component
@RequiredArgsConstructor
public class AgentxEngineDepsC {

    private final UsageLedgerService usageLedger;
    private final GoalService goalService;
    private final TurnNotifyService turnNotify;
    private final AgentWebhookService agentWebhookService;
    private final ChatRunBus chatRunBus;
    private final SessionLiveHub sessionLiveHub;
    private final McpToolLabelService mcpToolLabelService;
    private final JournalRotation journalRotation;
    private final KnowledgeMapper knowledgeMapper;
    private final AiDocumentMapper documentMapper;
    private final ChatService chatService;

    public UsageLedgerService usageLedger() {
        return usageLedger;
    }

    public GoalService goalService() {
        return goalService;
    }

    public TurnNotifyService turnNotify() {
        return turnNotify;
    }

    public AgentWebhookService agentWebhookService() {
        return agentWebhookService;
    }

    public ChatRunBus chatRunBus() {
        return chatRunBus;
    }

    public SessionLiveHub sessionLiveHub() {
        return sessionLiveHub;
    }

    public McpToolLabelService mcpToolLabelService() {
        return mcpToolLabelService;
    }

    public JournalRotation journalRotation() {
        return journalRotation;
    }

    public KnowledgeMapper knowledgeMapper() {
        return knowledgeMapper;
    }

    public AiDocumentMapper documentMapper() {
        return documentMapper;
    }

    public ChatService chatService() {
        return chatService;
    }
}
