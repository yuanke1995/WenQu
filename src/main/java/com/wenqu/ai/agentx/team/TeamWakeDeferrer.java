package com.wenqu.ai.agentx.team;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import lombok.extern.slf4j.Slf4j;

/**
 * 团队唤醒的「活轮补唤醒器」：唤醒请求在目标会话已有活轮时先挂账，等活轮收尾后再补起一轮。
 *
 * <p>为什么需要：框架的准入约定是「已有活轮就只入队，活轮下一步会读收件箱」，但消息若在
 * 活轮最后一次模型生成之后才到，活轮会直接收尾，收件箱里的消息就悬空了（lead 已给出
 * “正在撰写中”的旧汇总、任务完成后不再被叫醒）。这里只负责补这一脚，不改变正常唤醒路径。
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
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "team-wake-retry");
        t.setDaemon(true);
        return t;
    });

    public TeamWakeDeferrer(ChatRunRuntime runtime) {
        this.runtime = runtime;
    }

    /** 挂账一次补唤醒；同一会话只挂一次，避免多条消息触发多轮。 */
    public void defer(String uid, String sessionId, String agentId, String question, WakeInvoker invoker) {
        PendingWake pending = new PendingWake(uid, sessionId, agentId, question, invoker);
        if (deferred.putIfAbsent(sessionId, pending) == null) {
            schedule(sessionId);
        }
    }

    private void schedule(String sessionId) {
        scheduler.schedule(() -> retry(sessionId), 1500L, TimeUnit.MILLISECONDS);
    }

    private void retry(String sessionId) {
        PendingWake pending = deferred.get(sessionId);
        if (pending == null){ return; }
        try {
            if (runtime.turnIdOf(sessionId) != null) {
                schedule(sessionId);
                return;
            }
            deferred.remove(sessionId);
            pending.invoker().wake(pending.uid(), pending.sessionId(), pending.agentId(), pending.question());
        } catch (Exception e) {
            deferred.remove(sessionId);
            log.warn("[TEAM] 补唤醒失败 session={}: {}", sessionId, e.toString());
        }
    }
}
