package com.wenqu.ai.service.openrunapi;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.wenqu.ai.config.SecurityConfig;
import com.wenqu.ai.dto.OpenRunApprovalRequest;
import com.wenqu.ai.dto.OpenRunCreateRequest;
import com.wenqu.ai.dto.OpenRunSteerRequest;
import com.wenqu.ai.openapi.OpenApiScopes;
import com.wenqu.ai.openapi.RequestIdFilter;
import com.wenqu.ai.service.auth.ApiKeyService;
import com.wenqu.ai.service.ops.RateLimitService;
import com.wenqu.ai.service.openrun.OpenRunService;
import com.wenqu.ai.service.openrun.RunControlService;
import com.wenqu.ai.vo.protocol.OpenRunApprovalVo;
import com.wenqu.ai.vo.protocol.OpenRunArtifactsVo;
import com.wenqu.ai.vo.protocol.OpenRunSteerVo;
import com.wenqu.ai.vo.protocol.OpenRunStopVo;
import com.wenqu.ai.vo.protocol.OpenRunView;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;

/** v1 run 原语的 Key scope 校验、限流与请求解包编排。 */
@Service
@RequiredArgsConstructor
public class OpenRunWebService {

    private final OpenRunService openRunService;
    private final ApiKeyService apiKeyService;
    private final RateLimitService rateLimitService;
    private final RunControlService runControlService;

    public OpenRunView create(String agentId, OpenRunCreateRequest body, HttpServletRequest request) {
        String uid = RequestUser.uid();
        String keyId = (String) request.getAttribute(SecurityConfig.ATTR_API_KEY_ID);
        apiKeyService.requireScope(keyId, OpenApiScopes.RUNS_WRITE);
        rateLimitService.checkRateLimit("chat", uid);
        String question = body == null || body.getQuestion() == null ? null : String.valueOf(body.getQuestion());
        String sessionId = body == null || body.getSessionId() == null ? null : String.valueOf(body.getSessionId());
        String requestId = RequestIdFilter.current();
        return openRunService.create(new OpenRunService.CreateCmd(
                uid, keyId, agentId, question, sessionId,
                request.getHeader("Idempotency-Key"), requestId));
    }

    public OpenRunView detail(String id, HttpServletRequest request) {
        String keyId = (String) request.getAttribute(SecurityConfig.ATTR_API_KEY_ID);
        apiKeyService.requireScope(keyId, OpenApiScopes.RUNS_READ);
        return openRunService.detail(openRunService.mustOwn(RequestUser.uid(), id), RequestIdFilter.current());
    }

    public SseEmitter events(String id, String lastEventId, HttpServletRequest request) {
        String uid = RequestUser.uid();
        String keyId = (String) request.getAttribute(SecurityConfig.ATTR_API_KEY_ID);
        apiKeyService.requireScope(keyId, OpenApiScopes.RUNS_READ);
        openRunService.mustOwn(uid, id);
        long cursor = parseSeq(lastEventId);
        SseEmitter emitter = new SseEmitter(0L);
        openRunService.attach(id, cursor, emitter);
        return emitter;
    }

    public OpenRunApprovalVo approve(String id, OpenRunApprovalRequest body, HttpServletRequest request) {
        String keyId = (String) request.getAttribute(SecurityConfig.ATTR_API_KEY_ID);
        apiKeyService.requireScope(keyId, OpenApiScopes.RUNS_WRITE);
        return runControlService.approve(RequestUser.uid(), id, body == null ? null : body.toMap());
    }

    public OpenRunArtifactsVo artifacts(String id, HttpServletRequest request) {
        String keyId = (String) request.getAttribute(SecurityConfig.ATTR_API_KEY_ID);
        apiKeyService.requireScope(keyId, OpenApiScopes.RUNS_READ);
        return runControlService.artifacts(RequestUser.uid(), id);
    }

    public OpenRunSteerVo steer(String id, OpenRunSteerRequest body, HttpServletRequest request) {
        String keyId = (String) request.getAttribute(SecurityConfig.ATTR_API_KEY_ID);
        apiKeyService.requireScope(keyId, OpenApiScopes.RUNS_WRITE);
        String text = body == null || body.getText() == null ? null : String.valueOf(body.getText());
        return runControlService.steer(RequestUser.uid(), id, text);
    }

    public OpenRunStopVo stop(String id, HttpServletRequest request) {
        String keyId = (String) request.getAttribute(SecurityConfig.ATTR_API_KEY_ID);
        apiKeyService.requireScope(keyId, OpenApiScopes.RUNS_WRITE);
        return runControlService.stop(RequestUser.uid(), id);
    }

    private static long parseSeq(String raw) {
        if (raw == null || raw.isBlank()){ return 0L; }
        try {
            long v = Long.parseLong(raw.trim());
            return Math.max(0L, v);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}
