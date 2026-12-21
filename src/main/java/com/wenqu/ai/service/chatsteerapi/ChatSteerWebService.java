package com.wenqu.ai.service.chatsteerapi;

import com.wenqu.ai.agent.chat.ChatRequestValidator;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ChatRequest;
import com.wenqu.ai.dto.ChatSteerQueuedRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.dto.SteerRequest;
import com.wenqu.ai.service.chat.SteerQueueService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.chat.SteerAcceptedVo;
import com.wenqu.ai.vo.chat.SteerDropVo;
import com.wenqu.ai.vo.chat.SteerItemVo;
import com.wenqu.ai.vo.chat.SteerNowVo;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/** 运行中插话直送与插话队列编排。 */
@Service
@RequiredArgsConstructor
public class ChatSteerWebService {

    private final SteerQueueService steerQueue;
    private final ChatRunRuntime runtime;
    private final ChatRequestValidator validator;

    public ResultJson<SteerAcceptedVo> steerChatTurn(SteerRequest body, HttpServletRequest httpRequest) {
        String sessionId = body == null ? null : body.getSessionId();
        String text = body == null ? null : body.getText();
        if (sessionId == null || sessionId.isBlank() || text == null || text.isBlank()) {
            return ResultJson.error("缺少会话 ID 或插话内容");
        }
        List<String> images = body.getImages();
        validator.validateImages(images);
        validator.rejectApiKeyForWorkspaceSession(httpRequest, sessionId.trim());
        String uid = RequestUser.uid();
        List<ChatRequest.Attachment> attachments;
        try {
            attachments = validator.normalizeAttachments(body.getAttachments(), uid);
        } catch (BizException e) {
            return ResultJson.error(e.getMessage());
        }
        String messageId = runtime.steerTurn(sessionId.trim(), uid, text, images, attachments);
        return ResultJson.ok(new SteerAcceptedVo(messageId != null,
                messageId == null ? "" : messageId));
    }

    public ResultJson<SteerItemVo> enqueueSteer(SteerRequest body, HttpServletRequest httpRequest) {
        String sessionId = body == null ? null : body.getSessionId();
        String text = body == null ? null : body.getText();
        if (sessionId == null || sessionId.isBlank() || text == null || text.isBlank()) {
            return ResultJson.error("缺少会话 ID 或插话内容");
        }
        validator.validateImages(body.getImages());
        validator.rejectApiKeyForWorkspaceSession(httpRequest, sessionId.trim());
        try {
            return ResultJson.ok(steerQueue.enqueue(sessionId.trim(), RequestUser.uid(),
                    text, body.getImages(),
                    validator.normalizeAttachments(body.getAttachments(), RequestUser.uid())));
        } catch (IllegalArgumentException | BizException e) {
            return ResultJson.error(e.getMessage());
        }
    }

    public ResultJson<List<SteerItemVo>> steerQueue(String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return ResultJson.error("缺少会话 ID"); }
        return ResultJson.ok(steerQueue.list(sessionId.trim(), RequestUser.uid()));
    }

    public ResultJson<SteerNowVo> steerQueued(String itemId, ChatSteerQueuedRequest body) {
        String sessionId = body == null ? null : body.getSessionId();
        if (sessionId == null || sessionId.isBlank()){ return ResultJson.error("缺少会话 ID"); }
        return ResultJson.ok(steerQueue.steerNow(sessionId.trim(), RequestUser.uid(), itemId));
    }

    public ResultJson<SteerDropVo> dropQueued(String itemId, String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return ResultJson.error("缺少会话 ID"); }
        return ResultJson.ok(new SteerDropVo(
                steerQueue.drop(sessionId.trim(), RequestUser.uid(), itemId)));
    }
}
