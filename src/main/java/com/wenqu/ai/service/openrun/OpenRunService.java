package com.wenqu.ai.service.openrun;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.AgentMapper;
import com.wenqu.ai.mapper.RunMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.Run;
import com.wenqu.ai.model.RunEvent;
import com.wenqu.ai.quota.QuotaSubjectResolver;
import com.wenqu.ai.run.RunChatService;
import com.wenqu.ai.run.RunEventStore;
import com.wenqu.ai.run.RunPrincipal;
import com.wenqu.ai.run.RunStatus;
import com.wenqu.ai.service.agents.AgentService;
import com.wenqu.ai.service.ops.RateLimitService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.chat.TurnSource;
import com.wenqu.ai.util.TenantContext;
import com.wenqu.ai.vo.protocol.OpenRunDetailVo;
import com.wenqu.ai.vo.protocol.OpenRunTerminalVo;
import com.wenqu.ai.vo.protocol.OpenRunView;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 对外运行（OpenRun v1）统一落在 c_ai_run；状态机/事件/命令由 Run 内核承接，旧 c_ai_open_run 不再读写。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OpenRunService {

    private final RunMapper runMapper;
    private final RunEventStore eventStore;
    private final RunChatService runChatService;
    private final OpenRunEventStream eventStream;
    private final AgentMapper agentMapper;
    private final SessionService sessionService;
    private final RateLimitService rateLimitService;

    public record CreateCmd(String uid, String apiKeyId, String agentId, String question,
                            String sessionId, String idempotencyKey, String requestId) {
    }

    public OpenRunView create(CreateCmd cmd) {
        String uid = cmd.uid();
        String keyId = cmd.apiKeyId();
        String agentId = cmd.agentId();
        if (cmd.question() == null || cmd.question().isBlank()) {
            throw new BizException(400, "question 必填");
        }
        validateAgent(agentId);
        String tenantId = tenantOf();
        RunPrincipal principal = keyId == null || keyId.isBlank()
                ? RunPrincipal.user(uid) : RunPrincipal.apiKey(keyId);
        String idem = cmd.idempotencyKey() == null || cmd.idempotencyKey().isBlank()
                ? null : cmd.idempotencyKey().trim();
        if (idem != null) {
            Run hit = runMapper.findByIdempotency(tenantId, principal.type(), principal.id(), idem);
            if (hit != null) {
                return detail(hit, cmd.requestId(), true);
            }
        }
        // 幂等重放不扣限流令牌：命中已有 Run 的请求在上一分支已直接返回
        rateLimitService.checkRateLimit("chat", QuotaSubjectResolver.rateIdentityOrUser(keyId, uid));
        String sid;
        if (cmd.sessionId() == null || cmd.sessionId().isBlank()) {
            sid = sessionService.createSession(uid);
        } else {
            sid = sessionService.assertOwned(cmd.sessionId(), uid).getId();
        }
        ChatCommand chat = ChatCommand.builder()
                .sessionId(sid).question(cmd.question()).userId(uid)
                .agentId(agentId == null || agentId.isBlank() ? null : agentId)
                .source(TurnSource.OPENRUN).sourceName("open-run")
                .apiKey(keyId != null && !keyId.isBlank()).apiKeyId(keyId)
                .build();
        String runId = runChatService.startRun(chat, idem);
        Run row = runMapper.findByRunId(runId);
        log.info("[OPEN-RUN] 建轮 uid={} run={} session={} agent={}", uid, runId, sid, agentId);
        return detail(row, cmd.requestId(), false);
    }

    private static String tenantOf() {
        String t = TenantContext.current();
        return t == null || t.isBlank() ? "default" : t;
    }

    private void validateAgent(String agentId) {
        if (agentId == null || agentId.isBlank()) {
            return;
        }
        Agent agent = agentMapper.selectById(agentId);
        if (agent == null) {
            throw new BizException(400, "智能体不存在：" + agentId);
        }
        if (AgentService.isDisabled(agent)) {
            throw new BizException(400, "智能体已停用：" + agentId);
        }
    }

    public Run mustOwn(String uid, String runId) {
        Run row = runId == null ? null : runMapper.findByRunId(runId);
        if (row == null || !uid.equals(row.getUserId())) {
            throw new BizException(404, "运行不存在");
        }
        return row;
    }

    public OpenRunView detail(Run row, String requestId) {
        return detail(row, requestId, null);
    }

    private OpenRunView detail(Run row, String requestId, Boolean idempotent) {
        String rid = requestId == null ? "" : requestId;
        String createdAt = row.getCreateTime() == null ? null : row.getCreateTime().toString();
        String finishedAt = row.getFinishTime() == null ? null : row.getFinishTime().toString();
        String status = mapStatus(row.getStatus());
        String errorCode = row.getErrorCode();
        String errorMessage = row.getErrorMessage();
        if (RunStatus.INTERRUPTED.name().equals(row.getStatus()) && errorCode == null) {
            errorCode = "run_interrupted";
            errorMessage = "运行已中断（服务重启或进程退出）";
        }
        if (RunStatus.isTerminal(row.getStatus())) {
            Object output = terminalOutput(row);
            return new OpenRunTerminalVo(row.getRunId(), status, row.getSessionId(), row.getAgentId(),
                    createdAt, finishedAt, errorCode, errorMessage, output, rid, idempotent);
        }
        return new OpenRunDetailVo(row.getRunId(), status, row.getSessionId(), row.getAgentId(),
                createdAt, finishedAt, errorCode, errorMessage, null, rid, idempotent);
    }

    public String publicStatus(String runId) {
        Run row = runId == null ? null : runMapper.findByRunId(runId);
        return row == null ? "" : mapStatus(row.getStatus());
    }

    private static String mapStatus(String status) {
        if (RunStatus.SUCCEEDED.name().equals(status)) {
            return "succeeded";
        }
        if (RunStatus.STOPPED.name().equals(status)) {
            return "stopped";
        }
        if (RunStatus.FAILED.name().equals(status) || RunStatus.INTERRUPTED.name().equals(status)) {
            return "failed";
        }
        return "running";
    }

    private Object terminalOutput(Run row) {
        List<RunEvent> events = eventStore.eventsAfter(row.getRunId(), 0L);
        for (int i = events.size() - 1; i >= 0; i--) {
            RunEvent ev = events.get(i);
            if ("done".equals(ev.getEventType())) {
                Object parsed = parseOrRaw(ev.getPayloadJson());
                Map<String, Object> out = new LinkedHashMap<>();
                if (parsed instanceof Map<?, ?> m) {
                    out.putAll(castMap(m));
                }
                if (RunStatus.STOPPED.name().equals(row.getStatus())) {
                    out.put("status", "stopped");
                }
                return out;
            }
            if ("error".equals(ev.getEventType())) {
                return ev.getPayloadJson();
            }
        }
        return null;
    }

    private static Map<String, Object> castMap(Map<?, ?> m) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : m.entrySet()) {
            out.put(String.valueOf(e.getKey()), e.getValue());
        }
        return out;
    }

    private static Object parseOrRaw(String content) {
        try {
            return JSON.parse(content);
        } catch (Exception e) {
            return content;
        }
    }

    public void attach(String runId, long lastEventId, SseEmitter emitter) {
        eventStream.attach(runId, lastEventId, emitter);
    }
}
