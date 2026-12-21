package com.wenqu.ai.service.shareapi;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.ShareFeedbackRequest;
import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.model.Message;
import com.wenqu.ai.service.agents.AgentShareService;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.service.chat.ChatUploadService;
import com.wenqu.ai.service.knowledge.QaLogService;
import com.wenqu.ai.service.ops.RateLimitService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.vo.chat.ChatUploadedVo;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/** 游客附件上传与回答反馈。 */
@Service
@RequiredArgsConstructor
public class ShareAttachmentFeedbackService {
    private final ShareTenantGuard guard;
    private final RateLimitService rateLimitService;
    private final AgentShareService agentShareService;
    private final ChatUploadService chatUploadService;
    private final AuditService audit;
    private final MessageMapper messageMapper;
    private final SessionService sessionService;
    private final QaLogService qaLogService;

    public ResultJson<ChatUploadedVo> uploadAttachment(String token, String visitorId, MultipartFile file,
                                       HttpServletRequest request) {
        rateLimitService.checkRateLimit("upload", "ip:" + guard.clientIp(request));
        var ctx = agentShareService.resolveGuest(token);
        if (!AgentShareService.guestFilesOn(ctx.share())) {
            throw new BizException("该分享未开放附件上传");
        }
        String visitorUid = AgentShareService.visitorUid(visitorId);
        var saved = chatUploadService.save(file, visitorUid);
        audit.record("[AUDIT] 游客上传附件 ip={} agent={} file={} size={}",
                guard.clientIp(request), ctx.agent().getId(), saved.name(), saved.size());
        return ResultJson.ok(new ChatUploadedVo(saved.fileId(), saved.name(), saved.mime(), saved.size()),
                "上传完成");
    }

    public ResultJson<String> feedback(String token, ShareFeedbackRequest body, HttpServletRequest request) {
        rateLimitService.checkRateLimit("chat", "ip:" + guard.clientIp(request));
        agentShareService.resolveGuest(token);
        String visitorUid = AgentShareService.visitorUid(body == null ? null : body.getVisitorId());
        String messageId = body == null ? null : body.getMessageId();
        if (messageId == null || messageId.isBlank()) {
            throw new BizException("缺少 messageId");
        }
        Message msg = messageMapper.selectByIdIgnoreDeleted(messageId);
        if (msg == null) {
            throw new BizException(404, "消息不存在或已过撤销期");
        }
        sessionService.assertOwned(msg.getSessionId(), visitorUid);
        int rating = parseRating(body.getRating());
        qaLogService.feedback(messageId, rating, body.getFeedbackText());
        audit.record("[AUDIT] 游客反馈 ip={} session={} message={} rating={}",
                guard.clientIp(request), msg.getSessionId(), messageId, rating);
        return ResultJson.ok("感谢反馈");
    }

    private static int parseRating(Object raw) {
        if (raw == null) {
            return 0;
        }
        try {
            return Integer.parseInt(String.valueOf(raw).trim()) == 1 ? 1 : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
