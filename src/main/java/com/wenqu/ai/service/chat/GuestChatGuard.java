package com.wenqu.ai.service.chat;

import java.util.List;
import org.springframework.stereotype.Component;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.config.ConfigKeys;
import com.wenqu.ai.dto.ChatRequest;
import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.model.AgentShare;
import com.wenqu.ai.model.Message;
import com.wenqu.ai.service.agents.AgentShareService;
import com.wenqu.ai.service.config.ConfigService;
import lombok.RequiredArgsConstructor;

/**
 * 游客对话的前置校验（从 {@code ShareController.chat} 下沉）：字数、图片、附件、重新生成目标。
 *
 * <p>这些是「发布者能力开关 → 数量上限 → 形状/体积」的纯校验，与 HTTP 适配无关；下沉后 Controller
 * 只留编排，校验口径可独立单测。三道闸顺序不能反——开关关着时最该让游客看到「这个分享没开放 X」，
 * 而不是「单张图片不能超过 N MB」。
 *
 * <p>附件归属隔离落在 {@link ChatUploadService#stat}：文件不在该访客目录下即返回 null，
 * 拿别人的 fileId 过来只会得到「附件不存在或已过期」。
 *
 * @author yuanke
 */
@Component
@RequiredArgsConstructor
public class GuestChatGuard {

    private final ChatUploadService chatUploadService;
    private final MessageMapper messageMapper;
    private final ConfigService configService;

    /** 单条提问字数上限（与登录态同口径）。 */
    public int maxQuestionChars() {
        return Math.max(200, ConfigDefaults.CHAT_MAX_QUESTION_CHARS);
    }

    /** 校验提问字数，超限 fail-loud。 */
    public void assertQuestionLength(String message) {
        if (message == null || message.isBlank()){ throw new BizException("请输入内容"); }
        int max = maxQuestionChars();
        if (message.length() > max) {
            throw new BizException("单条内容过长（最多 " + max + " 字）");
        }
    }

    /**
     * 游客发图校验：发布者开关 → 数量 → 形状（须 data:image/* 的 data URL）→ 单张体积。
     * <p>开关关着却带图 = fail-loud，不静默丢弃：静默丢弃会让发布者收到「游客说发了图但答非所问」
     * 的投诉，双方都看不出真正原因。
     */
    public List<String> parseImages(AgentShare share, List<String> raw) {
        if (raw == null || raw.isEmpty()){ return List.of(); }
        if (!AgentShareService.guestImagesOn(share)) {
            throw new BizException("该分享未开放图片输入，请改用文字提问");
        }
        int maxImages = Math.max(1, ConfigDefaults.CHAT_MAX_IMAGES_PER_MESSAGE);
        if (raw.size() > maxImages){ throw new BizException("一次最多发送 " + maxImages + " 张图片"); }
        int maxMb = Math.max(1, ConfigDefaults.CHAT_MAX_IMAGE_MB);
        long maxBase64Chars = maxMb * 4L * 1024 * 1024 / 3; // base64 膨胀 4/3 后的字符量上限
        for (String img : raw) {
            int comma = img == null ? -1 : img.indexOf(',');
            if (comma <= 0 || !img.startsWith("data:image/")) {
                throw new BizException("图片格式不正确（需 data:image/* 的 data URL）");
            }
            if (img.length() - comma - 1 > maxBase64Chars) {
                throw new BizException("单张图片不能超过 " + maxMb + "MB");
            }
        }
        return raw;
    }

    /**
     * 游客附件校验：发布者开关 → 数量 → 逐个按 {@code (fileId, 访客 uid)} 查存在性与归属。
     * <p>名称与 MIME 一律以服务端落盘元信息为准（客户端可伪造展示名与类型）。
     */
    public List<ChatRequest.Attachment> parseAttachments(AgentShare share,
                                                         List<ChatRequest.Attachment> raw,
                                                         String visitorUid) {
        if (raw == null || raw.isEmpty()){ return List.of(); }
        if (!AgentShareService.guestFilesOn(share)) {
            throw new BizException("该分享未开放附件上传");
        }
        int maxAtt = Math.max(1, configService.getInt(ConfigKeys.CHAT_MAX_ATTACHMENTS_PER_MESSAGE, 5));
        if (raw.size() > maxAtt){ throw new BizException("一次最多上传 " + maxAtt + " 个附件"); }
        for (ChatRequest.Attachment att : raw) {
            if (att == null || att.getFileId() == null || att.getFileId().isBlank()) {
                throw new BizException("附件信息不完整（缺少上传标识，请重新上传）");
            }
            var meta = chatUploadService.stat(att.getFileId(), visitorUid);
            if (meta == null){ throw new BizException("附件不存在或已过期，请重新上传"); }
            att.setName(meta.name());
            att.setMime(meta.mime());
        }
        return raw;
    }

    /**
     * 「重新生成」被替换的旧回答：消息必须属于本会话、且必须是 assistant。
     * <p>会话归属已在调用点确认，这里只补「消息属不属于这个会话」——直接透传请求里的 ID
     * 会让任何拿到分享链接的人软删别人会话里的回答。
     */
    public String resolveReplaceTarget(String replaceMessageId, String sessionId) {
        if (replaceMessageId == null || replaceMessageId.isBlank()){ return null; }
        Message msg = messageMapper.selectByIdIgnoreDeleted(replaceMessageId);
        if (msg == null){ throw new BizException(404, "被替换的回答不存在或已过撤销期"); }
        if (!sessionId.equals(msg.getSessionId())) {
            throw new BizException(403, "被替换的回答不属于本会话");
        }
        if (!"assistant".equals(msg.getRole())) {
            throw new BizException("只能重新生成回答，不能替换提问");
        }
        return replaceMessageId;
    }
}
