package com.wenqu.ai.service.chatrunapi;

import org.springframework.stereotype.Service;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.dto.ChatStopRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.chat.ChatStopTurnVo;
import lombok.RequiredArgsConstructor;


/** 问答运行控制：停止本轮。 */
@Service
@RequiredArgsConstructor
public class ChatRunWebService {

    private final ChatRunRuntime runtime;

    public ResultJson<ChatStopTurnVo> stopChatTurn(ChatStopRequest body) {
        String sessionId = body == null ? null : body.getSessionId();
        if (sessionId == null || sessionId.isBlank()){ return ResultJson.error("缺少会话 ID"); }
        boolean stopped = runtime.stopTurn(sessionId.trim(), RequestUser.uid());
        return ResultJson.ok(new ChatStopTurnVo(stopped));
    }
}
