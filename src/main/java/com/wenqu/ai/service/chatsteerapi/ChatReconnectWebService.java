package com.wenqu.ai.service.chatsteerapi;

import java.util.LinkedHashMap;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.wenqu.ai.agent.chat.ChatRequestValidator;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.run.RunChatService;
import com.wenqu.ai.service.chat.SessionLiveHub;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.chat.ChatRunStatusVo;
import lombok.RequiredArgsConstructor;

/** 断线重连探测与接流编排。 */
@Service
@RequiredArgsConstructor
public class ChatReconnectWebService {

    private final RunChatService runChatService;
    private final ChatRequestValidator validator;
    private final SessionService sessionService;
    private final SessionLiveHub sessionLiveHub;

    public ResultJson<ChatRunStatusVo> chatRunStatus(String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return ResultJson.error("缺少会话 ID"); }
        return ResultJson.ok(runChatService.runStatus(sessionId.trim(), RequestUser.uid()));
    }

    public SseEmitter resumeChatTurn(String sessionId, HttpServletRequest httpRequest) {
        SseEmitter emitter = new SseEmitter(0L);
        if (sessionId == null || sessionId.isBlank()) {
            emitter.complete();
            return emitter;
        }
        validator.rejectApiKeyForWorkspaceSession(httpRequest, sessionId.trim());
        runChatService.resume(sessionId.trim(), RequestUser.uid(), emitter);
        return emitter;
    }

    /**
     * 会话事件订阅：首帧快照 + 后续稀疏事件（轮次起止/团队变更），页面打开期间保持一条连接。
     * 归属校验与 /chat/run 一致——只允许会话拥有者订阅。
     */
    public SseEmitter sessionLive(String sessionId, Long afterSeq) {
        SseEmitter emitter = new SseEmitter(0L);
        if (sessionId == null || sessionId.isBlank()) {
            emitter.complete();
            return emitter;
        }
        String sid = sessionId.trim();
        String uid = RequestUser.uid();
        sessionService.assertOwned(sid, uid);
        ChatRunStatusVo status = runChatService.runStatus(sid, uid);
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("running", status.running());
        if (status.turnId() != null){ snapshot.put("turnId", status.turnId()); }
        sessionLiveHub.subscribe(sid, afterSeq, snapshot, emitter);
        return emitter;
    }
}
