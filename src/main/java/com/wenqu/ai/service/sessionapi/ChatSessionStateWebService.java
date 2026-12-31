package com.wenqu.ai.service.sessionapi;

import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.run.RunLiveControl;
import com.wenqu.ai.agentx.FrameworkSessions;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.ChatSessionCompactRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.ops.RateLimitService;
import com.wenqu.ai.quota.QuotaSubjectResolver;
import com.wenqu.ai.service.session.SessionEventService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.agents.TodoBridge;
import com.wenqu.ai.util.ClientIp;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.session.SessionCompactVo;
import com.wenqu.ai.vo.session.SessionTodosVo;
import lombok.RequiredArgsConstructor;

/** 会话运行态：待办清单与上下文压缩。 */
@Service
@RequiredArgsConstructor
public class ChatSessionStateWebService {
    private final FrameworkSessions frameworkSessions;
    private final TodoBridge todoBridge;
    private final SessionEventService sessionEvents;
    private final RunLiveControl runtime;
    private final SessionService sessionService;
    private final RateLimitService rateLimitService;

    public ResultJson<SessionTodosVo> getSessionTodos(String sessionId, String turnId) {
        String uid = RequestUser.uid();
        sessionService.assertOwned(sessionId, uid);
        String doc;
        if (turnId != null && !turnId.isBlank()) {
            doc = sessionEvents.latestTodoOfTurn(sessionId, uid, turnId.trim());
        } else {
            doc = todoBridge.docJson(frameworkSessions.peek(uid, sessionId), "");
            if (doc == null || doc.isBlank()) {
                doc = sessionService.todosOf(sessionId);
            }
        }
        return ResultJson.ok(new SessionTodosVo(doc == null || doc.isBlank() ? null : JSON.parse(doc)));
    }

    /** 框架压缩回包 → 视图（scheduled=true 时只有前两键有值，其余按不出现处理）。 */
    private static SessionCompactVo compactVo(Map<String, Object> r) {
        return new SessionCompactVo(
                Boolean.TRUE.equals(r.get("scheduled")),
                r.get("compressedTurns") instanceof Number n1 ? n1.intValue() : 0,
                r.get("freedTokens") instanceof Number n2 ? n2.intValue() : null,
                r.get("summary") instanceof String sm ? sm : null,
                r.get("summaryTokens") instanceof Number n3 ? n3.intValue() : null);
    }

    public ResultJson<SessionCompactVo> compactSession(String sessionId, ChatSessionCompactRequest body,
                                                       HttpServletRequest httpRequest) {
        String userId = RequestUser.uid();
        sessionService.assertOwned(sessionId, userId);
        String identity = QuotaSubjectResolver.rateIdentity();
        rateLimitService.checkRateLimit("chat", identity != null ? identity : "ip:" + ClientIp.of(httpRequest));
        String instruction = body == null || body.getInstruction() == null ? "" : body.getInstruction().trim();
        if (instruction.length() > 200) {
            throw new BizException("摘要要求最长 200 字");
        }
        if (!runtime.tryBeginTurn(sessionId)) {
            throw new BizException("这个会话上一轮还在回答中，等回答结束或先停止本轮，再压缩上下文");
        }
        try {
            Map<String, Object> r = frameworkSessions.compactNow(userId, sessionId, instruction);
            SessionCompactVo vo = compactVo(r);
            if (vo.summary() != null && !vo.summary().isBlank()) {
                sessionService.updateHistorySummary(sessionId, vo.summary(), vo.compressedTurns());
            }
            return ResultJson.ok(vo, vo.scheduled() ? "已排到下一次提问前压缩" : "压缩完成");
        } finally {
            runtime.endTurnMutex(sessionId);
        }
    }
}
