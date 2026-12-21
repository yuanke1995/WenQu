package com.wenqu.ai.agent.chat;

import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.dto.ChatRequest;
import com.wenqu.ai.service.chat.ChatAttachmentService;
import com.wenqu.ai.service.chat.MessageWrite;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.user.UserImageService;
import com.wenqu.ai.util.UntrustedContent;

import java.util.List;
import java.util.Map;

/**
 * 运行中插话（steer）的随行部分：附件正文注入、图片落盘、消息落库与收据登记。
 */
final class ChatSteerSupport {

    private final ChatAttachmentService chatAttachments;
    private final UserImageService userImages;
    private final SessionService sessionService;

    ChatSteerSupport(ChatAttachmentService chatAttachments, UserImageService userImages,
                     SessionService sessionService) {
        this.chatAttachments = chatAttachments;
        this.userImages = userImages;
        this.sessionService = sessionService;
    }

    static List<String> dataUrls(List<String> images) {
        return images == null ? List.of()
                : images.stream().filter(u -> u != null && u.startsWith("data:")).toList();
    }

    /** 交付给框架的那一份文本：用户原话 +（可选）附件正文信封。 */
    String buildModelText(String capped, List<ChatRequest.Attachment> atts, String userId) {
        // 附件正文随这句话一起交给框架：与本轮提问同一条注入口径（抽文本、总量截断、外部内容套信封）。
        // 交付的是「用户原话 + 附件正文」，落库与界面上给的仍是用户原话。
        StringBuilder modelText = new StringBuilder(ChatCommand.decorateSteerQuestion(capped));
        if (!atts.isEmpty()) {
            String block = chatAttachments.buildContextText(chatAttachments.prepare(atts, userId));
            if (!block.isBlank()) {
                modelText.append('\n').append(UntrustedContent.envelope("附件正文", block));
            }
        }
        return modelText.toString();
    }

    /** 把交付用 data URL 落盘拿回显 URL；没有可用图时返回 null。 */
    List<String> persistImages(List<String> dataUrls) {
        if (dataUrls.isEmpty()) {
            return null;
        }
        List<String> urls = userImages.processDisplay(dataUrls).stream()
                .map(UserImageService.UserImage::url)
                .filter(u -> u != null && !u.isBlank()).toList();
        return urls.isEmpty() ? null : urls;
    }

    List<Map<String, Object>> attachmentMetas(List<ChatRequest.Attachment> atts, String userId) {
        return chatAttachments.metas(atts, userId);
    }

    String appendUserMessage(String sessionId, String capped, List<String> imageUrls,
                             List<Map<String, Object>> attMetas, String turnId) {
        return sessionService.appendMessage(MessageWrite.builder()
                .sessionId(sessionId)
                .role("user")
                .content(capped)
                .images(imageUrls)
                .attachments(attMetas.isEmpty() ? null : JSON.toJSONString(attMetas))
                .turnId(turnId)
                .build());
    }

    void recordReceipt(ChatRunRuntime.SteerOutcome outcome, String capped,
                       List<String> imageUrls, List<Map<String, Object>> attMetas) {
        SteerReceipts.add(outcome.turnId(), new SteerReceipts.SteerAck(outcome.receiptId(), capped,
                outcome.messageId(), imageUrls == null ? List.of() : imageUrls, attMetas));
    }

}
