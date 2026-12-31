package com.wenqu.ai.run;

import java.util.List;
import java.util.Map;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.chat.SteerReceipts;
import com.wenqu.ai.dto.ChatRequest;
import com.wenqu.ai.service.chat.ChatAttachmentService;
import com.wenqu.ai.service.chat.MessageWrite;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.user.UserImageService;
import com.wenqu.ai.util.UntrustedContent;

/** 运行中插话（steer）的随行部分：附件正文注入、图片落盘、消息落库与收据登记。 */
final class RunSteerSupport {

    private final ChatAttachmentService chatAttachments;
    private final UserImageService userImages;
    private final SessionService sessionService;

    RunSteerSupport(ChatAttachmentService chatAttachments, UserImageService userImages,
                    SessionService sessionService) {
        this.chatAttachments = chatAttachments;
        this.userImages = userImages;
        this.sessionService = sessionService;
    }

    static List<String> dataUrls(List<String> images) {
        return images == null ? List.of()
                : images.stream().filter(u -> u != null && u.startsWith("data:")).toList();
    }

    String buildModelText(String capped, List<ChatRequest.Attachment> atts, String userId) {
        StringBuilder modelText = new StringBuilder(ChatCommand.decorateSteerQuestion(capped));
        if (!atts.isEmpty()) {
            String block = chatAttachments.buildContextText(chatAttachments.prepare(atts, userId));
            if (!block.isBlank()) {
                modelText.append('\n').append(UntrustedContent.envelope("附件正文", block));
            }
        }
        return modelText.toString();
    }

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

    void recordReceipt(RunSteerControl.SteerOutcome outcome, String capped,
                       List<String> imageUrls, List<Map<String, Object>> attMetas) {
        SteerReceipts.add(outcome.turnId(), new SteerReceipts.SteerAck(outcome.receiptId(), capped,
                outcome.messageId(), imageUrls == null ? List.of() : imageUrls, attMetas));
    }
}
