package com.wenqu.ai.service.sessionapi;

import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.agentx.FrameworkSessions;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ChatSessionCompactRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.RateLimitService;
import com.wenqu.ai.service.SessionEventService;
import com.wenqu.ai.service.SessionService;
import com.wenqu.ai.service.TodoBridge;
import com.wenqu.ai.util.ClientIp;
import com.wenqu.ai.util.RequestUser;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;

/** 会话运行态：待办清单与上下文压缩。 */
@Service
@RequiredArgsConstructor
public class ChatSessionStateWebService {
    private final FrameworkSessions frameworkSessions;
    private final TodoBridge todoBridge;
    private final SessionEventService sessionEvents;
    private final ChatRunRuntime runtime;
    private final SessionService sessionService;
    private final RateLimitService rateLimitService;

    public ResultJson getSessionTodos(String sessionId, String turnId) {
        String uid = RequestUser.uid();
        sessionService.assertOwned(sessionId, uid);
        Map<String, Object> out = new HashMap<>();
        String doc;
        if (turnId != null && !turnId.isBlank()) {
            doc = sessionEvents.latestTodoOfTurn(sessionId, uid, turnId.trim());
        } else {
            doc = todoBridge.docJson(frameworkSessions.peek(uid, sessionId), "");
            if (doc == null || doc.isBlank()) {
                doc = sessionService.todosOf(sessionId);
            }
        }
        out.put("todos", doc == null || doc.isBlank() ? null : JSON.parse(doc));
        return ResultJson.ok(out);
    }

    public ResultJson compactSession(String sessionId, ChatSessionCompactRequest body, HttpServletRequest httpRequest) {
        String userId = RequestUser.uid();
        sessionService.assertOwned(sessionId, userId);
        rateLimitService.checkRateLimit("chat", RequestUser.SYSTEM.equals(userId)
                ? "ip:" + ClientIp.of(httpRequest) : "user:" + userId);
        String instruction = body == null || body.getInstruction() == null ? "" : body.getInstruction().trim();
        if (instruction.length() > 200) {
            throw new BizException("摘要要求最长 200 字");
        }
        if (!runtime.tryBeginTurn(sessionId)) {
            throw new BizException("这个会话上一轮还在回答中，等回答结束或先停止本轮，再压缩上下文");
        }
        try {
            Map<String, Object> r = frameworkSessions.compactNow(userId, sessionId, instruction);
            boolean scheduled = Boolean.TRUE.equals(r.get("scheduled"));
            if (r.get("summary") instanceof String summary && !summary.isBlank()) {
                sessionService.updateHistorySummary(sessionId, summary,
                        r.get("compressedTurns") instanceof Number n ? n.longValue() : 0L);
            }
            return ResultJson.ok(r, scheduled ? "已排到下一次提问前压缩" : "压缩完成");
        } finally {
            runtime.endTurnMutex(sessionId);
        }
    }
}
