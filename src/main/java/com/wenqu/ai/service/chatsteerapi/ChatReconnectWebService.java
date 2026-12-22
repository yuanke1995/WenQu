package com.wenqu.ai.service.chatsteerapi;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.wenqu.ai.agent.chat.ChatRequestValidator;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.chat.ChatRunStatusVo;
import lombok.RequiredArgsConstructor;

/** 断线重连探测与接流编排。 */
@Service
@RequiredArgsConstructor
public class ChatReconnectWebService {

    private final ChatRunRuntime runtime;
    private final ChatRequestValidator validator;

    public ResultJson<ChatRunStatusVo> chatRunStatus(String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return ResultJson.error("缺少会话 ID"); }
        return ResultJson.ok(runtime.runStatus(sessionId.trim(), RequestUser.uid()));
    }

    public SseEmitter resumeChatTurn(String sessionId, HttpServletRequest httpRequest) {
        SseEmitter emitter = new SseEmitter(0L);
        if (sessionId == null || sessionId.isBlank()) {
            emitter.complete();
            return emitter;
        }
        validator.rejectApiKeyForWorkspaceSession(httpRequest, sessionId.trim());
        runtime.resumeTurn(sessionId.trim(), RequestUser.uid(), emitter);
        return emitter;
    }
}
