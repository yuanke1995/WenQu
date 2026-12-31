package com.wenqu.ai.run;

import org.springframework.stereotype.Service;
import com.wenqu.ai.mapper.RunMapper;
import com.wenqu.ai.model.Run;
import lombok.RequiredArgsConstructor;

/** 非回合内旁路事件（目标态/团队/产物等）统一写入当前 Run 事件日志，不再使用旧内存总线。 */
@Service
@RequiredArgsConstructor
public class RunLiveEventPublisher {

    private final RunMapper runMapper;
    private final RunEventStore eventStore;

    /** 推给某会话当前活跃 Run（进程内通道优先；跨副本/无常驻通道时落 RunEvent 供订阅者读）。 */
    public boolean publishToSession(String sessionId, String type, String payload) {
        if (sessionId == null || sessionId.isBlank() || type == null) {
            return false;
        }
        if (RunExecutionRegistry.emitToActive(sessionId, type, payload)) {
            return true;
        }
        Run run = runMapper.findActiveBySession(sessionId);
        if (run == null) {
            return false;
        }
        eventStore.append(run.getRunId(), type, payload);
        return true;
    }

    /** 与 {@link #publishToSession} 同义（镜像/状态事件同样走 Run 事件日志）。 */
    public void publishMirrorToSession(String sessionId, String type, String payload) {
        publishToSession(sessionId, type, payload);
    }

    public boolean hasActive(String sessionId) {
        return sessionId != null && !sessionId.isBlank()
                && runMapper.findActiveBySession(sessionId) != null;
    }

    public boolean aliveAnywhere(String sessionId) {
        return hasActive(sessionId);
    }
}
