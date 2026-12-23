package com.wenqu.ai.service.openrun;

import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.AgentMapper;
import com.wenqu.ai.mapper.OpenRunMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.OpenRun;
import com.wenqu.ai.vo.protocol.OpenRunDetailVo;
import com.wenqu.ai.vo.protocol.OpenRunTerminalVo;
import com.wenqu.ai.vo.protocol.OpenRunView;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 对外开放运行的建轮 / 归属 / 状态 / 事件流。
 *
 * <p>建 run 不复制引擎：直接调 {@link com.wenqu.ai.service.chat.ChatService#chat} 同一条流水线，出口用
 * {@link OpenRunEmitter}（收集型通道的子类）。{@code chat()} 内部自行提交流水线线程并立即返回，
 * 所以 POST 能马上把 runId 交回集成方，事件由投影层在流水线线程里逐帧写回放缓冲。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OpenRunService {

    private final OpenRunMapper mapper;
    private final RunEventReplay replay;
    private final OpenRunStarter starter;
    private final OpenRunEventStream eventStream;
    private final OpenRunFinisher finisher;
    private final AgentMapper agentMapper;

    /** 建一次运行的请求参数包。 */
    public record CreateCmd(String uid, String apiKeyId, String agentId, String question,
                            String sessionId, String idempotencyKey, String requestId) {
    }

    /** 建一次运行；Idempotency-Key 命中时直接回同一 runId，不新起轮 */
    public OpenRunView create(CreateCmd cmd) {
        String uid = cmd.uid();
        String apiKeyId = cmd.apiKeyId();
        String agentId = cmd.agentId();
        String question = cmd.question();
        String sessionId = cmd.sessionId();
        String idempotencyKey = cmd.idempotencyKey();
        String requestId = cmd.requestId();
        if (question == null || question.isBlank()) {
            throw new BizException(400, "question 必填");
        }
        String idem = idempotencyKey == null || idempotencyKey.isBlank() ? null : idempotencyKey.trim();
        if (idem != null) {
            OpenRun hit = starter.findIdempotent(uid, idem);
            if (hit != null) {
                return detail(hit, requestId, true);
            }
        }
        validateAgent(agentId);
        OpenRun row = starter.create(new OpenRunStarter.CreateCmd(
                uid, apiKeyId, agentId, question, sessionId, idem, requestId, finisher::finish));
        return detail(row, requestId);
    }

    private void validateAgent(String agentId) {
        if (agentId == null || agentId.isBlank()){ return; }
        Agent agent = agentMapper.selectById(agentId);
        if (agent == null) {
            throw new BizException(400, "智能体不存在：" + agentId);
        }
        // 对外 run 与站内问答同一口径：停用的智能体立即不可用，不能靠建新 run 绕开
        if (com.wenqu.ai.service.agents.AgentService.isDisabled(agent)) {
            throw new BizException(400, "智能体已停用：" + agentId);
        }
    }

    /** 归属校验：run 不存在与非本人同码，避免用 403/404 差异探测别人的 runId */
    public OpenRun mustOwn(String uid, String runId) {
        OpenRun row = runId == null ? null : mapper.selectById(runId);
        if (row == null || !row.getUid().equals(uid)) {
            throw new BizException(404, "运行不存在");
        }
        return row;
    }

    /** GET /runs/{id} 与 run.done 同口径 */
    public OpenRunView detail(OpenRun row, String requestId) {
        return detail(row, requestId, null);
    }

    private OpenRunView detail(OpenRun row, String requestId, Boolean idempotent) {
        row = eventStream.reapIfAbandoned(row);
        String rid = requestId == null ? "" : requestId;
        String createdAt = row.getCreateTime() == null ? null : row.getCreateTime().toString();
        String finishedAt = row.getFinishTime() == null ? null : row.getFinishTime().toString();
        String terminal = replay.terminalData(row.getRunId());
        if (terminal != null) {
            Object output;
            try {
                output = JSON.parseObject(terminal, Map.class);
            } catch (Exception e) {
                output = terminal;
            }
            return new OpenRunTerminalVo(row.getRunId(), row.getStatus(), row.getSessionId(),
                    row.getAgentId(), createdAt, finishedAt, row.getErrorCode(), row.getErrorMessage(),
                    output, rid, idempotent);
        }
        return new OpenRunDetailVo(row.getRunId(), row.getStatus(), row.getSessionId(),
                row.getAgentId(), createdAt, finishedAt, row.getErrorCode(), row.getErrorMessage(),
                row.getAnswer(), rid, idempotent);
    }

    /**
     * SSE 事件流：先按 Last-Event-ID 回放，再轮询回放缓冲推增量，直到终态。
     * <p>缓冲过期时如实回 {@code snapshot + run.error(resume_expired)}，由 SDK 降级重拉
     * GET /runs/{id}；不把过期伪装成一条新流从头开始。</p>
     */
    public void pump(String runId, long lastEventId, SseEmitter emitter) {
        eventStream.pump(runId, lastEventId, emitter);
    }

    /** 回放首帧 + 启动后台推送；用 commonPool 而非问答池，长连接不占业务线程 */
    public void attach(String runId, long lastEventId, SseEmitter emitter) {
        eventStream.attach(runId, lastEventId, emitter);
    }
}
