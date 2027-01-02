package com.wenqu.ai.service.chat;

import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.run.RunLiveControl;
import com.wenqu.ai.run.RunSseDispatcher;
import com.wenqu.ai.dto.ChatRequest;
import com.wenqu.ai.service.session.SessionEventService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.user.UserImageService;
import lombok.extern.slf4j.Slf4j;

/**
 * 被挡下提问的收束协作者：提问落库、错误帧下发、消息行失败原因与账本留痕。
 *
 * <p>从 {@link ChatService} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Slf4j
@Component
public class ChatRejectionRecorder {

    private final SessionService sessionService;
    private final SessionEventService sessionEventService;
    /** 附件元信息落库的共用口径（工作流路径用；与框架引擎同一个方法，见 metasJson 的类注释） */
    private final ChatAttachmentService chatAttachments;
    /** 被挡下的那一问也要带回图片，故与引擎一样持有图片落盘口（字段名不叫 userImages：本类里那是提问入参的惯用局部名） */
    private final UserImageService userImageService;
    private final RunLiveControl runtime;

    public ChatRejectionRecorder(SessionService sessionService, SessionEventService sessionEventService,
                                 ChatAttachmentService chatAttachments, UserImageService userImageService,
                                 RunLiveControl runtime) {
        this.sessionService = sessionService;
        this.sessionEventService = sessionEventService;
        this.chatAttachments = chatAttachments;
        this.userImageService = userImageService;
        this.runtime = runtime;
    }

    /** 错误帧下发 + 提问落库 + 消息行失败原因收尾（这一轮不发起就收束）。 */
    void rejectTurn(SseEmitter emitter, ChatCommand cmd, String turnId, String message) {
        String sessionId = cmd.getSessionId();
        String userId = cmd.getUserId();
        final String tid = turnId == null || turnId.isBlank()
                ? UUID.randomUUID().toString().replace("-", "") : turnId;
        appendRejectedQuestion(cmd, sessionId, tid);
        log.warn("[FAIL-LOUD] 本轮不发起: session={} turn={} {}", sessionId, tid, message);
        runtime.sendSseEvent(new RunSseDispatcher.SseEvent(
                emitter, "error", message, sessionId, userId, tid, true));
        runtime.completeEmitter(emitter);
    }

    /**
     * 同步预检（HTTP 400）就把这一问挡下时的留痕：400 照旧由调用方抛，但那一问要留在对话里并带上原因。
     * <p>与 {@code rejectTurn} 同一条口径，区别只是这条路没有 SSE 通道可发帧——前端拿 400 的 msg
     * 当场就弹得出错误卡，缺的是「刷一下页面还在」。不补这一笔，用户读到的就是「软件吞了我一句话」。
     * <p>请求体在这里按同一形状拼一份最小命令对象：预检排在命令装配之前，不为一条留痕去挪校验顺序。
     */
    public void recordRejectedQuestion(String sessionId, String userId, ChatRequest request, String message) {
        final String tid = UUID.randomUUID().toString().replace("-", "");
        appendRejectedQuestion(ChatCommand.builder()
                .sessionId(sessionId).userId(userId)
                .question(request.getQuestion())
                .userImages(request.getImages())
                .attachments(request.getAttachments())
                .mentions(request.getMentions())
                .historyRefs(request.getHistoryRefs())
                .skills(request.getSkills())
                .regenerate(request.isRegenerate())
                .build(), sessionId, tid);
        sessionEventService.append(sessionId, userId, tid, "error", message);
        sessionService.saveTurnFailure(sessionId, tid, message);
    }

    /**
     * 被挡下那一问的落库：与引擎/工作流那两处同一个形状（附件、@ 引用、# 历史引用、图片都带上）。
     * <p>图片走 {@code processDisplay}：本轮压根没跑起来，谈不上「模型能不能读图」，落盘回显就够了。
     */
    private void appendRejectedQuestion(ChatCommand cmd, String sessionId, String turnId) {
        // 重新生成/插话的提问在上一句请求里已经落过，再写一条就是同一问问两遍
        if (cmd.isRegenerate() || cmd.isFromSteer()){ return; }
        if (cmd.getQuestion() == null || cmd.getQuestion().isBlank()){ return; }
        try {
            List<String> urls = userImageService.processDisplay(cmd.getUserImages()).stream()
                    .map(UserImageService.UserImage::url).toList();
            List<ChatRequest.HistoryRef> historyRefs = cmd.getHistoryRefs();
            List<String> skills = cmd.getSkills();
            sessionService.appendMessage(MessageWrite.builder()
                    .sessionId(sessionId)
                    .role("user")
                    .content(cmd.getQuestion())
                    .images(urls.isEmpty() ? null : urls)
                    .attachments(chatAttachments.metasJson(cmd.getAttachments(), cmd.uploadOwnerUid()))
                    .mentions(cmd.getMentions() == null || cmd.getMentions().isEmpty()
                            ? null : JSON.toJSONString(cmd.getMentions()))
                    .historyRefs(historyRefs == null || historyRefs.isEmpty()
                            ? null : JSON.toJSONString(historyRefs))
                    .skills(skills == null || skills.isEmpty() ? null : JSON.toJSONString(skills))
                    .turnId(turnId)
                    .build());
        } catch (Exception e) {
            // 问没留住不碍「这一轮被挡下」这件事本身：帧照发、日志照记，只是刷新后读不回这一句
            log.warn("[FAIL-LOUD] 被挡下的提问落库失败: session={} {}", sessionId, e.getMessage());
        }
    }
}
