package com.wenqu.ai.service.shareapi;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.config.ConfigKeys;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.agents.AgentShareService;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.ops.RateLimitService;
import com.wenqu.ai.service.chat.SessionShareService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import com.wenqu.ai.vo.share.AgentShareInfoVo;
import com.wenqu.ai.vo.share.ShareSessionPageVo;

/** 分享页公开信息、会话只读分享与分享产物下载。 */
@Service
@RequiredArgsConstructor
public class SharePortalService {
    private final ShareTenantGuard guard;
    private final RateLimitService rateLimitService;
    private final AgentShareService agentShareService;
    private final SessionShareService sessionShareService;
    private final ConfigService configService;
    private final AuditService audit;

    public ResultJson<ShareSessionPageVo> sharedSession(String token, HttpServletRequest request) {
        rateLimitService.checkRateLimit("share-read", "ip:" + guard.clientIp(request));
        var share = sessionShareService.resolvePublic(token);
        if (share == null) {
            throw new BizException(404, "分享链接无效或已停止访问");
        }
        return guard.inOwnerTenant(share.getCreatedBy(), () -> ResultJson.ok(new ShareSessionPageVo(
                sessionShareService.sessionTitle(share.getSessionId()),
                share.getCreateTime(),
                sessionShareService.publicHistory(share.getSessionId()))));
    }

    public ResultJson<AgentShareInfoVo> info(String token, HttpServletRequest request) {
        rateLimitService.checkRateLimit("share-read", "ip:" + guard.clientIp(request));
        var ctx = agentShareService.resolveGuest(token);
        return ResultJson.ok(new AgentShareInfoVo(
                ctx.agent().getName() == null ? "" : ctx.agent().getName(),
                ctx.agent().getDescription() == null ? "" : ctx.agent().getDescription(),
                ctx.agent().getIcon() == null ? "" : ctx.agent().getIcon(),
                ctx.agent().getIsBuiltin() != null && ctx.agent().getIsBuiltin() == 1,
                AgentShareService.guestImagesOn(ctx.share()),
                AgentShareService.guestFilesOn(ctx.share()),
                Math.max(1, ConfigDefaults.CHAT_MAX_IMAGES_PER_MESSAGE),
                Math.max(1, ConfigDefaults.CHAT_MAX_IMAGE_MB),
                Math.max(1, configService.getInt(ConfigKeys.CHAT_MAX_ATTACHMENTS_PER_MESSAGE, 5)),
                Math.max(1, configService.getInt(ConfigKeys.CHAT_MAX_ATTACHMENT_MB, 15)),
                Math.max(200, ConfigDefaults.CHAT_MAX_QUESTION_CHARS)));
    }

    public ResponseEntity<Resource> downloadArtifact(String token, int seq, HttpServletRequest request) {
        rateLimitService.checkRateLimit("share-read", "ip:" + guard.clientIp(request));
        var artifact = sessionShareService.sharedArtifact(token, seq);
        if (artifact == null) {
            throw new BizException(404, "产物不存在或分享链接已失效");
        }
        String encoded = URLEncoder.encode(artifact.filename(), StandardCharsets.UTF_8).replace("+", "%20");
        audit.record("[AUDIT] 分享产物下载 token={} file={} seq={}", token, artifact.filename(), seq);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + encoded + "\"; filename*=UTF-8''" + encoded)
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(new FileSystemResource(artifact.file()));
    }
}
