package com.wenqu.ai.agentx.team;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.agent.chat.TurnRegistry;
import lombok.extern.slf4j.Slf4j;

/**
 * 团队唤醒的「活轮补唤醒器」：唤醒请求在目标会话已有活轮时先挂账，等活轮收尾后再补起一轮。
 *
 * <p>为什么需要：框架的准入约定是「已有活轮就只入队，活轮下一步会读收件箱」，但消息若在
 * 活轮最后一次模型生成之后才到，活轮会直接收尾，收件箱里的消息就悬空了（lead 已给出
 * “正在撰写中”的旧汇总、任务完成后不再被叫醒）。这里只负责补这一脚，不改变正常唤醒路径。
 *
 * <p>触发方式：订阅 {@link TurnRegistry#onTurnCleared}，轮收尾即回调检查是否还有挂账；
 * 不再按 1.5s 定时轮询 {@code turnIdOf}。
 *
 * @author yuanke
 */
@Component
@Slf4j
public class TeamWakeDeferrer {

    /** 补唤醒回调（由 {@link TeamWakeService#wake} 提供，保留原唤醒问题）。 */
    @FunctionalInterface
    public interface WakeInvoker {
        void wake(String uid, String sessionId, String agentId, String question);
    }

    private record PendingWake(String uid, String sessionId, String agentId, String question,
                               WakeInvoker invoker) {}

    private final ChatRunRuntime runtime;
    private final Map<String, PendingWake> deferred = new ConcurrentHashMap<>();
    private final Map<String, Runnable> unsubs = new ConcurrentHashMap<>();

    public TeamWakeDeferrer(ChatRunRuntime runtime) {
        this.runtime = runtime;
    }

    /** 挂账一次补唤醒；同一会话只挂一次，避免多条消息触发多轮。 */
    public void defer(String uid, String sessionId, String agentId, String question, WakeInvoker invoker) {
        PendingWake pending = new PendingWake(uid, sessionId, agentId, question, invoker);
        if (deferred.putIfAbsent(sessionId, pending) == null) {
            watchTurnEnd(sessionId);
        }
    }

    /** 活轮还在则订阅其结束通知；已空闲则立即补唤醒。 */
    private void watchTurnEnd(String sessionId) {
        if (deferred.get(sessionId) == null){ return; }
        if (runtime.turnIdOf(sessionId) == null) {
            fire(sessionId);
            return;
        }
        unsubs.computeIfAbsent(sessionId, k -> TurnRegistry.onTurnCleared(sessionId, () -> {
            unsubs.remove(sessionId);
            watchTurnEnd(sessionId);
        }));
        // 竞态兜底：注册监听的一瞬间上一轮刚好收尾，通知可能已错过
        if (runtime.turnIdOf(sessionId) == null) {
            Runnable unsub = unsubs.remove(sessionId);
            if (unsub != null){ unsub.run(); }
            fire(sessionId);
        }
    }

    private void fire(String sessionId) {
        PendingWake pending = deferred.remove(sessionId);
        if (pending == null){ return; }
        try {
            pending.invoker().wake(pending.uid(), pending.sessionId(), pending.agentId(), pending.question());
        } catch (Exception e) {
            log.warn("[TEAM] 补唤醒失败 session={}: {}", sessionId, e.toString());
        }
    }
}
