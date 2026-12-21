package com.wenqu.ai.service.shareapi;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.agents.AgentShareService;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.service.retrieval.ImageUrlSigner;
import com.wenqu.ai.service.knowledge.QaLogService;
import com.wenqu.ai.service.ops.RateLimitService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.vo.share.ShareVisitorClearedVo;
import com.wenqu.ai.vo.share.ShareVisitorSessionsVo;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/** 游客历史会话查询与清除。 */
@Service
@RequiredArgsConstructor
public class ShareVisitorHistoryService {
    private final ShareTenantGuard guard;
    private final RateLimitService rateLimitService;
    private final AgentShareService agentShareService;
    private final SessionService sessionService;
    private final ImageUrlSigner imageUrlSigner;
    private final QaLogService qaLogService;
    private final AuditService audit;

    public ResultJson<List<Map<String, Object>>> history(String token, String sessionId, String visitorId,
                                                         HttpServletRequest request) {
        rateLimitService.checkRateLimit("share-read", "ip:" + guard.clientIp(request));
        var ctx = agentShareService.resolveGuest(token);
        String visitorUid = AgentShareService.visitorUid(visitorId);
        return guard.inOwnerTenant(ctx.owner().getUid(), () -> {
            try {
                sessionService.assertOwned(sessionId, visitorUid);
            } catch (BizException e) {
                return ResultJson.ok(List.of());
            }
            var history = sessionService.getRecentHistory(sessionId, 20);
            if (history == null) {
                return ResultJson.error("历史读取失败，请稍后重试");
            }
            imageUrlSigner.signMessageMedia(history);
            List<String> msgIds = history.stream()
                    .map(m -> m.get("messageId") == null ? null : String.valueOf(m.get("messageId")))
                    .filter(id -> id != null && !id.isBlank()).distinct().toList();
            Map<String, Integer> ratings = qaLogService.loadFeedbackRatings(msgIds);
            for (Map<String, Object> msg : history) {
                Object mid = msg.get("messageId");
                if (mid == null) {
                    continue;
                }
                Integer fb = ratings.get(String.valueOf(mid));
                if (fb != null) {
                    msg.put("fb", fb);
                }
            }
            return ResultJson.ok(history);
        });
    }

    public ResultJson<ShareVisitorSessionsVo> sessions(String token, String visitorId, HttpServletRequest request) {
        rateLimitService.checkRateLimit("share-read", "ip:" + guard.clientIp(request));
        var ctx = agentShareService.resolveGuest(token);
        return guard.inOwnerTenant(ctx.owner().getUid(), () -> ResultJson.ok(new ShareVisitorSessionsVo(
                sessionService.listSessionsForAgent(
                        AgentShareService.visitorUid(visitorId), ctx.agent().getId(), 50))));
    }

    public ResultJson<ShareVisitorClearedVo> clearSessions(String token, String visitorId,
                                                          HttpServletRequest request) {
        var ctx = agentShareService.resolveGuest(token);
        rateLimitService.checkRateLimit("share-read", "ip:" + guard.clientIp(request));
        int deleted = guard.inOwnerTenant(ctx.owner().getUid(), () -> sessionService.deleteSessionsOfVisitor(
                AgentShareService.visitorUid(visitorId), ctx.agent().getId()));
        audit.record("[AUDIT] 游客清除会话 ip={} agent={} 会话数={}",
                guard.clientIp(request), ctx.agent().getId(), deleted);
        return ResultJson.ok(new ShareVisitorClearedVo(deleted));
    }
}
