package com.wenqu.ai.service.openrun;

import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.mapper.OpenRunMapper;
import com.wenqu.ai.model.OpenRun;
import com.wenqu.ai.service.chat.ChatRunBus;
import com.wenqu.ai.service.chat.ChatService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.chat.TurnSource;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

/**
 * 对外开放运行的建轮侧：幂等命中查询、落 OpenRun 行、写 run.started、挂总线旁路并调起问答流水线。
 *
 * <p>从 {@link OpenRunService} 拆出，保持建轮行为与总线旁路登记口径不变。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OpenRunStarter {

    private final OpenRunMapper mapper;
    private final SessionService sessionService;
    private final ChatService chatService;
    private final RunEventReplay replay;
    private final ChatRunBus chatRunBus;

    /**
     * 运行期的总线旁路句柄（runId → 取消订阅）。
     * <p>产物事件由工具线程按 sessionId 发到运行总线，而对外 run 的通道是收集型（不登记总线），
     * 靠这条旁路才能把 {@code artifact.created} 投影出去；终结时必须取消，否则同一会话的帧会
     * 一直复制给已经结束的 run。</p>
     */
    private final Map<String, Runnable> busTaps = new ConcurrentHashMap<>();

    /** Idempotency-Key 命中时回同一行；未命中返回 null。 */
    OpenRun findIdempotent(String uid, String idem) {
        if (idem == null){ return null; }
        return mapper.selectOne(new LambdaQueryWrapper<OpenRun>()
                .eq(OpenRun::getUid, uid).eq(OpenRun::getIdempotencyKey, idem).last("LIMIT 1"));
    }

    /** 建一次运行的参数包（归属、智能体、问题、会话、幂等/请求标识与终态回调）。 */
    record CreateCmd(String uid, String apiKeyId, String agentId, String question,
                     String sessionId, String idem, String requestId,
                     BiConsumer<String, OpenRunEmitter.Terminal> onFinish) {
    }

    /** 建一次运行并调起流水线；返回刚落的行（供调用方组装 detail）。 */
    OpenRun create(CreateCmd req) {
        String uid = req.uid();
        String apiKeyId = req.apiKeyId();
        String agentId = req.agentId();
        String question = req.question();
        String sessionId = req.sessionId();
        String idem = req.idem();
        String requestId = req.requestId();
        BiConsumer<String, OpenRunEmitter.Terminal> onFinish = req.onFinish();
        // 显式 sessionId 才持久（D2）；没传就按本次调用新建一个，归属恒为 Key 签发人
        String sid;
        if (sessionId == null || sessionId.isBlank()) {
            sid = sessionService.createSession(uid);
        } else {
            sid = sessionService.assertOwned(sessionId, uid).getId();
        }
        String runId = UUID.randomUUID().toString().replace("-", "");
        OpenRun row = new OpenRun();
        row.setRunId(runId);
        row.setSessionId(sid);
        row.setUid(uid);
        row.setAgentId(agentId == null || agentId.isBlank() ? null : agentId);
        row.setApiKeyId(apiKeyId);
        row.setIdempotencyKey(idem);
        row.setStatus("running");
        row.setIdempotentHit(0);
        row.setCreateTime(LocalDateTime.now());
        mapper.insert(row);

        // run.started 必须手写：ChatService 对收集型通道刻意不发 turn_start（没有请求体秒表基准）
        Map<String, Object> started = new LinkedHashMap<>();
        started.put("runId", runId);
        started.put("sessionId", sid);
        started.put("agentId", row.getAgentId() == null ? "" : row.getAgentId());
        started.put("status", "running");
        replay.append(runId, 1L, "run.started", JSON.toJSONString(started));

        OpenRunEmitter emitter = new OpenRunEmitter(runId, requestId, replay, t -> {
            Runnable untap = busTaps.remove(runId);
            if (untap != null){ untap.run(); }
            onFinish.accept(runId, t);
        });
        ChatCommand cmd = ChatCommand.builder()
                .sessionId(sid).question(question).userId(uid)
                .agentId(row.getAgentId())
                .source(TurnSource.USER).sourceName("open-run")
                .build();
        busTaps.put(runId, chatRunBus.tap(sid, emitter::onBusFrame));
        chatService.chat(cmd, emitter);
        log.info("[OPEN-RUN] 建轮 uid={} run={} session={} agent={}", uid, runId, sid, row.getAgentId());
        return row;
    }
}
