package com.wenqu.ai.service.shareapi;

import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ChatRequest;
import com.wenqu.ai.dto.ShareChatRequest;
import com.wenqu.ai.service.agents.AgentShareService;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.service.chat.ChatService;
import com.wenqu.ai.service.chat.GuestChatGuard;
import com.wenqu.ai.service.model.ModelRegistryService;
import com.wenqu.ai.service.ops.RateLimitService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.chat.ShareBudgetService;
import com.wenqu.ai.service.user.UserRoleService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;

/** 游客免登录流式对话：限流、发布者模型复核、预算/多模态校验、临时会话与 guestMode 问答。 */
@Service
@RequiredArgsConstructor
public class ShareChatWebService {
    private final ShareTenantGuard guard;
    private final RateLimitService rateLimitService;
    private final AgentShareService agentShareService;
    private final ModelRegistryService modelRegistryService;
    private final UserRoleService userRoleService;
    private final ShareBudgetService shareBudgetService;
    private final GuestChatGuard guestChatGuard;
    private final SessionService sessionService;
    private final ChatService chatService;
    private final AuditService audit;

    public SseEmitter chat(String token, ShareChatRequest body, HttpServletRequest request) {
        long receivedAtMs = System.currentTimeMillis();
        rateLimitService.checkRateLimit("chat", "ip:" + guard.clientIp(request));
        var ctx = agentShareService.resolveGuest(token);
        var owner = ctx.owner();
        if (owner.getStatus() != null && owner.getStatus() == 0) {
            throw new BizException("分享不存在或已停止访问");
        }
        String modelRef = ctx.share().getModelRef() == null ? "" : ctx.share().getModelRef();
        if (!modelRef.isBlank()) {
            modelRegistryService.assertUsable(modelRef, owner.getUid(), userRoleService.primaryRole(owner.getUid()));
        }
        String message = body.getMessage();
        guestChatGuard.assertQuestionLength(message);
        String visitorUid = AgentShareService.visitorUid(body.getVisitorId());
        shareBudgetService.checkGuestTurn(ctx.share().getId(), visitorUid);
        List<String> images = guestChatGuard.parseImages(ctx.share(), body.getImages());
        List<ChatRequest.Attachment> attachments =
                guestChatGuard.parseAttachments(ctx.share(), body.getAttachments(), visitorUid);
        Map<String, String> variables = AgentShareService.variablesEnabled(ctx.share())
                ? ChatCommand.normalizeVariables(body.getVariables()) : null;
        SseEmitter emitter = new SseEmitter(0L);
        guard.inOwnerTenant(owner.getUid(), () -> {
            String sessionId = prepareSession(body, visitorUid);
            String replaceMessageId = guestChatGuard.resolveReplaceTarget(body.getReplaceMessageId(), sessionId);
            sessionService.recordTurnAgent(sessionId, ctx.agent().getId(), ctx.agent().getName());
            chatService.chat(ChatCommand.builder()
                    .sessionId(sessionId).question(message.trim()).userId(owner.getUid())
                    .receivedAtMs(receivedAtMs)
                    .userImages(images).attachments(attachments).skills(List.of())
                    .agentId(ctx.agent().getId()).modelOverride(modelRef).guestMode(true)
                    .guestUid(visitorUid).shareId(ctx.share().getId())
                    .guestMcpServers(AgentShareService.guestMcpServersOf(ctx.share()))
                    .attachmentOwnerUid(visitorUid)
                    .regenerate(body.isRegenerate()).replaceMessageId(replaceMessageId)
                    .variables(variables)
                    .build(), emitter);
            agentShareService.incrementVisit(ctx.share().getId());
            audit.record("[AUDIT] 游客对话 ip={} agent={} session={} 图片={} 附件={} 重新生成={}",
                    guard.clientIp(request), ctx.agent().getId(), sessionId,
                    images.size(), attachments.size(), body.isRegenerate());
            return null;
        });
        return emitter;
    }

    private String prepareSession(ShareChatRequest body, String visitorUid) {
        String sessionId = body.getSessionId();
        if (sessionId == null || sessionId.isBlank()) {
            return sessionService.createSession(visitorUid);
        }
        try {
            sessionService.assertOwned(sessionId, visitorUid);
            return sessionId;
        } catch (BizException e) {
            if (e.getCode() == 404) {
                return sessionService.ensureSession(sessionId, visitorUid);
            }
            throw e;
        }
    }
}
