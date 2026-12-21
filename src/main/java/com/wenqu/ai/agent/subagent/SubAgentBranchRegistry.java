package com.wenqu.ai.agent.subagent;

import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.agentx.FrameworkSessions;
import com.wenqu.ai.service.chat.CollectingSseEmitter;
import com.wenqu.ai.service.session.SessionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 子智能体分支的会话与句柄登记：派发/续用子会话、收口取消与临时会话回收。
 *
 * <p>从 {@link SubAgentBranchRuntime} 拆出，运行簿记（跑一轮）与会话生命周期分离。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SubAgentBranchRegistry {

    private final SessionService sessionService;
    private final FrameworkSessions frameworkSessions;
    private final ChatRunRuntime runtime;

    /** 一支正在跑的分支（叫停所需的最小身份） */
    private record BranchHandle(String childSession, String userId, CollectingSseEmitter sink) {
    }

    /**
     * 这一轮派出去、跑完后<b>保留</b>的子会话。
     * <p>以前分支一结束就删：续问只能重建一条失忆的子轮，审批放行也跟着一条临时会话一起消失。
     * 现在保留到父轮收尾再统一回收，同一轮内的 agent_send 能续上下文；团队成员的持久会话不删。
     */
    private record ChildSession(String sessionId, String userId, boolean teamMode) {
    }

    /** 父会话 → 正在跑的分支：父轮结束或强制同步超时要能精确叫停并收口待办。 */
    private final ConcurrentHashMap<String, Set<BranchHandle>> branches = new ConcurrentHashMap<>();

    private final java.util.Map<String, Set<ChildSession>> childSessions = new ConcurrentHashMap<>();

    /**
     * 这一支该跑在哪条子会话：同一句柄的第二次咨询续用第一次那条，否则新建。
     * <p>续用前按库验存（子轮可能已被回收/删除）；团队成员的持久会话按名册复用，跑完只回 IDLE。
     */
    String childSessionFor(BranchRequest req) {
        String reuse = req.conversation() == null ? null : req.conversation().childSessionId();
        if (reuse != null && !reuse.isBlank()) {
            try {
                var s = sessionService.sessionById(reuse);
                if (s != null && req.userId() != null && req.userId().equals(s.getUserId())) {
                    trackChild(req, reuse);
                    log.info("[SUBAGENT] 续用子会话: agent={} session={} parent={}",
                            req.childAgentName(), reuse, req.parentSessionId());
                    return reuse;
                }
            } catch (RuntimeException e) {
                log.debug("[SUBAGENT] 续用子会话校验失败，按新建处理 session={}: {}", reuse, e.getMessage());
            }
            log.info("[SUBAGENT] 续用目标已不存在，重建子会话: agent={} old={}",
                    req.childAgentName(), reuse);
        }
        String child;
        if (req.teamMode()) {
            child = sessionService.createTeamSession(req.userId(),
                    req.teamRootSessionId() == null ? req.parentSessionId() : req.teamRootSessionId(),
                    req.parentSessionId(),
                    // 名字兜底：memberName 为空时用子智能体名，绝不留空（否则面板只能显示 sessionId）
                    (req.memberName() == null || req.memberName().isBlank())
                            ? req.childAgentName() : req.memberName(),
                    req.childAgentId());
        } else {
            child = sessionService.createTempSession(req.userId());
            // 临时会话也要有父链：审批放行按根会话归集、嵌套派遣回溯都靠这两个字段。
            // 没有它，子会话自己会被当成根，放行就挂到一条下一次不再使用的临时会话上。
            sessionService.bindBranchLineage(child, req.parentSessionId(), rootFor(req));
        }
        trackChild(req, child);
        return child;
    }

    String rootFor(BranchRequest req) {
        if (req.teamRootSessionId() != null && !req.teamRootSessionId().isBlank()) {
            return req.teamRootSessionId();
        }
        if (req.parentSessionId() != null) {
            try {
                var parent = sessionService.sessionById(req.parentSessionId());
                if (parent != null && parent.getRootSessionId() != null
                        && !parent.getRootSessionId().isBlank()) {
                    return parent.getRootSessionId();
                }
            } catch (RuntimeException ignored) {
                // 父会话读不到就按它自身当根：至少不把放行挂到子会话自己头上
            }
        }
        return req.parentSessionId();
    }

    void trackChild(BranchRequest req, String childSession) {
        if (childSession == null || childSession.isBlank()){ return; }
        childSessions.computeIfAbsent(req.parentSessionId(), k -> ConcurrentHashMap.newKeySet())
                .add(new ChildSession(childSession, req.userId(), req.teamMode()));
    }

    void register(String parentSessionId, String childSession, String userId, CollectingSseEmitter sink) {
        BranchHandle h = new BranchHandle(childSession, userId, sink);
        branches.computeIfAbsent(parentSessionId, k -> ConcurrentHashMap.newKeySet()).add(h);
    }

    void unregister(String parentSessionId, String childSession) {
        Set<BranchHandle> set = branches.get(parentSessionId);
        if (set == null){ return; }
        BranchHandle target = null;
        for (BranchHandle h : set) {
            if (h.childSession() != null && h.childSession().equals(childSession)) {
                target = h;
                break;
            }
        }
        if (target == null){ return; }
        set.remove(target);
        if (set.isEmpty()){ branches.remove(parentSessionId, set); }
    }

    /** 父轮结束（正常/停止/异常）：这一轮派出去、还在跑的分支全部收口。 */
    public void cancelAll(String parentSessionId) {
        Set<BranchHandle> set = branches.get(parentSessionId);
        if (set == null){ return; }
        for (BranchHandle h : List.copyOf(set)){ cancelHandle(h, "父轮已结束"); }
    }

    private void cancelHandle(BranchHandle h, String reason) {
        try {
            h.sink().cancel(reason);
        } catch (Exception ignored) {
            // 通道已被收掉不影响下一步收口
        }
        try {
            frameworkSessions.markPendingTerminal(h.userId(), h.childSession(), "STOPPED");
        } catch (Exception ignored) {
            // 下一轮启动期清理会兜底
        }
        try {
            runtime.stopTurn(h.childSession(), h.userId());
        } catch (Exception e) {
            log.warn("[SUBAGENT] 叫停分支失败 session={}: {}", h.childSession(), e.getMessage());
        }
    }

    /**
     * 子轮结束（正常/异常/被叫停）时还挂着的待办一律落 STOPPED：
     * 临时会话马上要删，PENDING 留着只会在父会话刷新时被重建出一张点了没反应的卡
     */
    void markPendingTerminal(String userId, String childSession) {
        try {
            frameworkSessions.markPendingTerminal(userId, childSession, "STOPPED");
        } catch (Exception ignored) {
            // 收口失败不影响回答，下一次启动期清理会兜底
        }
    }

    /**
     * 父轮收尾：回收这一轮建出来的临时子会话（团队成员的持久会话只回 IDLE，不删）。
     * <p>延迟几秒再删：父轮收口时的 cancelAll 只是叫停，子轮可能还在写终态；立即删会把那一段截断。
     */
    public void cleanupChildSessions(String parentSessionId) {
        Set<ChildSession> set = parentSessionId == null ? null : childSessions.remove(parentSessionId);
        if (set == null || set.isEmpty()){ return; }
        List<ChildSession> temp = set.stream().filter(c -> !c.teamMode()).toList();
        if (temp.isEmpty()){ return; }
        CompletableFuture.delayedExecutor(5, TimeUnit.SECONDS)
                .execute(() -> {
                    for (ChildSession c : temp) {
                        // 5 秒内已经开启了新一轮（同一轮续问/紧接着的"继续"）：这一条还在用，留给下一次收尾。
                        if (runtime.turnIdOf(c.sessionId()) != null){ continue; }
                        try {
                            frameworkSessions.evictSession(c.userId(), c.sessionId());
                        } catch (RuntimeException ignored) {
                            // 实例可能早已回收
                        }
                        try {
                            sessionService.deleteSession(c.userId(), c.sessionId());
                        } catch (RuntimeException e) {
                            log.debug("[SUBAGENT] 临时子会话回收失败 session={}: {}", c.sessionId(), e.getMessage());
                        }
                    }
                });
    }
}
