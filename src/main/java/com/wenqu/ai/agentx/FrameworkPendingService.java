package com.wenqu.ai.agentx;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.hitl.HitlCardStore;
import io.agentscope.core.session.SessionEvent;
import lombok.RequiredArgsConstructor;

/**
 * 框架待办登记/归属查询、跟随位与本进程存活判定。
 */
@RequiredArgsConstructor
class FrameworkPendingService {

    private final FrameworkSessionStore store;
    private final HitlCardStore cards;
    private final AgentxCluster cluster;

    /** 本轮新出现的待办登记归属，供答复端点找回会话。 */
    public void notePending(String sessionKey, Map<String, SessionEvent> pending) {
        for (String requestId : pending.keySet()) {
            store.pendingOwner.put(requestId, sessionKey);
        }
    }

    /**
     * 这张待办属于哪条会话：本进程的登记表是快路径，查不到就问 {@code c_ai_tool_approval}——
     * 它是待办归属的真相源，所以<b>不另在 Redis 记一份</b>（两份归属迟早漂移，一份不会）。
     * 答复打到没有跑过这一轮的副本上，也能靠这里找回会话。
     */
    String ownerOf(String requestId) {
        if (requestId == null) {
            return null;
        }
        String local = store.pendingOwner.get(requestId);
        if (local != null) {
            return local;
        }
        var row = cards.findApproval(requestId);
        if (row == null || row.getSessionId() == null) {
            return null;
        }
        String uid = (row.getUserId() == null || row.getUserId().isBlank()) ? "guest" : row.getUserId();
        String sessionKey = uid + "|" + row.getSessionId();
        store.pendingOwner.put(requestId, sessionKey);
        return sessionKey;
    }

    /**
     * 占住这一条会话的跟随位：占到才该起一轮续跑（占不到说明已经有人在跟，不该有两个循环读同一条会话——
     * 那会各落一条助手消息）。
     */
    public boolean reserveFollower(String sessionKey) {
        if (sessionKey == null) {
            return false;
        }
        if (store.followers.putIfAbsent(sessionKey, Boolean.TRUE) != null) {
            return false;// 本副本已有人在跟
        }
        if (cluster.acquireFollow(sessionKey)) {
            return true;
        }
        store.followers.remove(sessionKey);   // 别的副本占着这个位置，让位并撤销本地那格
        return false;
    }

    /**
     * 开新一轮问答时强制占位：这一路是权威的提问者（轮级互斥已经保证同会话同时只有一轮在答），
     * 不能因为上一轮的续跑还没让位就不跟。
     */
    public void claimFollower(String sessionKey) {
        if (sessionKey == null) {
            return;
        }
        store.followers.put(sessionKey, Boolean.TRUE);
        cluster.claimFollow(sessionKey);   // 新一轮的提问者权威：跨副本也照样占住
    }

    /** 跟随循环退出（正常收尾、超时、叫停都算）：让位，之后再有答复就补起一个新的。 */
    public void releaseFollower(String sessionKey) {
        if (sessionKey == null) {
            return;
        }
        store.followers.remove(sessionKey);
        cluster.releaseFollow(sessionKey);
    }

    public boolean hasFollower(String sessionKey) {
        // 「答完有没有人接着把这一轮跑完并落库」必须跨副本答：跟随循环在别的副本上也在读同一条会话
        return sessionKey != null && (store.followers.containsKey(sessionKey)
                || cluster.followHeld(sessionKey));
    }

    /** 带「为什么问」的版本（审批卡）：reason 一并落库（空 reason 与旧口径逐字一致）。 */
    public boolean recordPending(FrameworkSessions.PendingReq req) {
        if (req.requestId() == null || req.requestId().isBlank()) {
            return false;
        }
        store.pendingOwner.put(req.requestId(), req.sessionKey());
        // 归集父会话：分支轮用直接的 parent，团队成员轮用根（成员轮 parent 为空，但审批必须归到根，
        // 否则「本会话都允许」与同工具待办的批量放行找不到它）。
        ChatCommand cmd = req.cmd();
        String approvalParent = cmd.getRootSessionId() != null && !cmd.getRootSessionId().isBlank()
                ? cmd.getRootSessionId() : cmd.getParentSessionId();
        return cards.recordPending(new HitlCardStore.FrameworkPending(
                req.requestId(), cmd.getSessionId(), cmd.getUserId(), req.turnId(),
                req.toolName(), req.requestArgs(), approvalParent, cmd.getParentTurnId(), req.reason()));
    }

    /**
     * 这张待办此刻是否可答：卡片行持久在 {@code c_ai_tool_approval}、框架会话状态持久在 Redis stateStore，
     * 进程重启/实例被淘汰后答复都能从库里取回归属、重建会话续跑。所以不再以「进程内还持有实例」判死；
     * 真接不动时由答复入口返回 NOT_FOUND 并把卡片收成 INTERRUPTED。
     */
    public boolean isLive(String requestId) {
        var rec = cards.findApproval(requestId);
        return rec != null && "PENDING".equals(rec.getStatus());
    }

    /**
     * 提问卡前台等待到点、已按 pending 把说明送回模型：这一行不作废，落成 {@code CONTINUED}
     * （DSH 的同名状态）——卡片仍可答，答案不再回灌那次工具调用，而是作为一条用户消息 steer 进会话。
     * <p>摘掉归属：框架那条待办已经结算，本轮收尾的「一锅端」不该再碰它。
     */
    public void markAskContinued(String requestId, String notice) {
        if (requestId == null) {
            return;
        }
        store.pendingOwner.remove(requestId);
        cards.markContinued(requestId, notice);
    }

    /**
     * 这条会话当前挂着的第一个框架待办 requestId（团队消息等待用）：
     * team_wait 挂起后，后来的成员消息要据此 respond 恢复那一轮。没有待办返回 null。
     */
    public String pendingRequestIdOf(String userId, String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return null;
        }
        String key = (userId == null || userId.isBlank() ? "guest" : userId) + "|" + sessionId;
        for (Map.Entry<String, String> e : store.pendingOwner.entrySet()) {
            if (key.equals(e.getValue())) {
                return e.getKey();
            }
        }
        return null;
    }

    /**
     * 等待预算用尽或用户叫停：把这条会话还挂着的待办落成终态并摘掉归属。
     * <p>不落终态的话库里永远留着 PENDING——刷新后端点还会把一张已经作废的卡片重建出来，
     * 用户答了才发现什么都没发生。超时与叫停都不替用户代答（既有口径），这里只改状态。
     *
     * @param status {@code TIMEOUT}=等满预算，{@code STOPPED}=用户叫停（与手写侧
     *               {@code AgentxPendingAbandoner} 同一组词）
     */
    public void markPendingTerminal(String userId, String sessionId, String status) {
        if (sessionId == null || sessionId.isBlank()) {
            return;
        }
        markPendingTerminal((userId == null || userId.isBlank() ? "guest" : userId) + "|" + sessionId, status);
    }

    /** 这条会话（含子分支归集到父会话的卡）是否还有 PENDING 待办。 */
    public boolean hasPendingForSession(String sessionId) {
        return cards.hasPendingForSession(sessionId);
    }

    /** 按待办 ID 收口：重启后 pendingOwner 已丢，仍能按会话快照里的 requestId 把行落成终态。 */
    public void markPendingTerminal(Collection<String> requestIds, String status) {
        if (requestIds == null || requestIds.isEmpty()) {
            return;
        }
        cards.markPendingTerminal(requestIds, status);
        for (String id : requestIds) {
            store.pendingOwner.remove(id);
        }
    }

    public void markPendingTerminal(String sessionKey, String status) {
        if (sessionKey == null) {
            return;
        }
        for (Map.Entry<String, String> e : new LinkedHashMap<>(store.pendingOwner).entrySet()) {
            if (!sessionKey.equals(e.getValue())) {
                continue;
            }
            // 只收口仍 PENDING 的行：已答/已 CONTINUED 的卡不能被叫停或超时覆盖
            cards.transition(e.getKey(), "PENDING", status, null);
            store.pendingOwner.remove(e.getKey());
        }
    }

    /**
     * 这些待办在问渠侧是不是都已经没人能答了（记录已落终态，或压根没落过库）。
     * <p>给「上一轮停在等人裁决、这一轮再也起不动」的自愈判据用：恢复端点只列 PENDING，
     * 所以非 PENDING 就等于这张卡不会再有人答——框架那一轮不该继续占着会话。见 {@code abandoned} 的调用方。
     */
    public boolean abandoned(Collection<String> requestIds) {
        if (requestIds == null || requestIds.isEmpty()) {
            return true;
        }
        for (String id : requestIds) {
            var rec = cards.findApproval(id);
            if (rec != null && "PENDING".equals(rec.getStatus())) {
                return false;
            }
        }
        return true;
    }
}
