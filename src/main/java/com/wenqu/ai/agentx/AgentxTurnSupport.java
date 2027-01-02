package com.wenqu.ai.agentx;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.service.chat.MessageWrite;
import com.wenqu.ai.agent.permission.ExecutionPolicy;
import com.wenqu.ai.agent.permission.SandboxMode;
import com.wenqu.ai.agentx.turn.TurnPromptAssembler;
import com.wenqu.ai.engine.RunChannel;
import com.wenqu.ai.engine.RunEventType;
import com.wenqu.ai.service.chat.ChatAttachmentService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.skill.SkillStatsStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 一轮里的几处通用小动作（从 AgentscopeChatEngine 抽出）：问题落库、取本轮挂载工具名、
 * 发点名技能命中帧。它们被 chat/followTurn 调用，各自依赖单一，收在一处。
 *
 * @author yuanke
 */
@Slf4j
@RequiredArgsConstructor
public class AgentxTurnSupport {

    private final ChatAttachmentService attachments;
    private final SessionService sessionService;
    private final WenquAgentxTools tools;
    private final SkillStatsStore skillStatsStore;

    public String appendQuestion(ChatCommand cmd, String turnId, List<String> userImgUrls) {
        String messageId = sessionService.appendMessage(MessageWrite.builder()
                .sessionId(cmd.getSessionId())
                .role("user")
                .content(cmd.getQuestion())
                .images(userImgUrls == null || userImgUrls.isEmpty() ? null : userImgUrls)
                .attachments(attachments.metasJson(cmd.getAttachments(), cmd.uploadOwnerUid()))
                .mentions(TurnPromptAssembler.mentionsJson(cmd.getMentions()))
                .historyRefs(TurnPromptAssembler.historyRefsJson(cmd.getHistoryRefs()))
                .skills(TurnPromptAssembler.skillsJson(cmd.getSkills()))
                .turnId(turnId)
                .build());
        if (messageId != null && cmd.getEditVariantGroup() != null && !cmd.getEditVariantGroup().isBlank()) {
            sessionService.setMessageVariant(messageId, cmd.getEditVariantGroup());
        }
        return messageId;
    }

    public java.util.Set<String> mountedToolNames(ChatCommand cmd, ExecutionPolicy policy,
                                               AgentxTurnSlot slot) {
        try {
            java.util.Set<String> out = new LinkedHashSet<>(tools.turnGroupedNames(cmd, policy));
            AgentxTurnSlot.Surface surface = slot == null ? null : slot.surface();
            if (surface != null) {
                if (surface.runCodeMounted()){ out.add("run_code"); }
                addFrameworkSurface(out, surface, policy);
            }
            return out;
        } catch (RuntimeException e) {
            log.debug("[agentx] 取本轮挂载工具名失败，本轮不追加工具分工段: {}", e.toString());
            return Set.of();
        }
    }

    /** 框架原生工具（deliver_artifact 等）不在注册中心里，按工具面那份清单并进来；只读档/API Key 按名禁用已在 policy.deny 里。 */
    private void addFrameworkSurface(Set<String> out, AgentxTurnSlot.Surface surface, ExecutionPolicy policy) {
        if (surface.rawCallbacks() == null){ return; }
        if (policy.sandboxMode() == SandboxMode.READ_ONLY){ return; }
        Set<String> framework = Set.copyOf(WenquAgentxTools.frameworkSurfaceToolNames());
        for (var cb : surface.rawCallbacks()) {
            if (cb == null || cb.getToolDefinition() == null){ continue; }
            String name = cb.getToolDefinition().name();
            if (framework.contains(name) && !policy.denies(name)){ out.add(name); }
        }
    }

    public void emitPickedSkillHits(ChatCommand cmd, RunChannel channel) {
        List<String> picked = cmd.getSkills();
        if (picked == null || picked.isEmpty()){ return; }
        for (String raw : picked) {
            if (raw == null || raw.isBlank()){ continue; }
            // 智能体「指定」模式存的是 {uid}/{name} 引用串，命中帧与统计都用裸名
            String name = raw.contains("/") ? raw.substring(raw.lastIndexOf('/') + 1) : raw.trim();
            if (name.isEmpty()){ continue; }
            skillStatsStore.recordRead(cmd.getUserId(), name, cmd.getSessionId());
            try {
                channel.emit(RunEventType.SKILL_HIT, com.alibaba.fastjson2.JSON.toJSONString(
                        java.util.Map.of("name", name, "source", "picked")));
            } catch (RuntimeException gone) {
                log.debug("[SKILL] skill_hit 帧没发出去（通道已收）: session={} skill={}",
                        cmd.getSessionId(), name);
            }
        }
    }

}
