package com.wenqu.ai.agentx;

import java.util.List;
import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.permission.ExecutionPolicy;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.state.AgentState;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 会话权限档位「执行时刷新」：不在切换接口里推运行时内存，而是在每一次工具权限裁决之前，
 * 按会话的当前档位现算一遍本轮策略；变了就把本轮的派生状态一起换掉。
 *
 * <p><b>为什么是拉不是推</b>：权威源一直是会话的 {@code permission_preset}（由
 * {@link WenquAgentxPolicyService#policyFor} 解析）。在切换接口里直接改轮槽位、框架权限上下文与
 * 工具面，等于把同一件事复制成多个写点，还依赖进程内对象和跨副本广播；漏一条消息或跨过一个
 * 副本，就会让「库里的档位」和「本轮实际怎么判」不一致。这里改为在裁决点先对一次源：
 * 没变就是原值；变了就在同一把锁里把三处派生状态换成新策略，再返回给调用方。
 *
 * <p>刷新的是「本轮执行快照」不是权限意图：它随轮存在，丢了/没刷成，下一次裁决还会重新对源；
 * 跨副本也各自对库，不依赖通知。已在执行的命令、脚本与已经发出的审批按发起时的策略走完。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class AgentxLivePolicy {

    private final WenquAgentxPolicyService policyService;
    private final WenquAgentxToolSurfaceService surfaceService;
    private final WenquAgentxRunCodeService runCodeService;
    private final FrameworkSessions sessions;

    /**
     * 工具裁决前调用：把本轮策略与派生状态对齐到会话当前档位。
     *
     * @return 当前生效策略；本轮已不在（轮间空档）返回 null，调用方回落自己手里的策略
     */
    ExecutionPolicy refresh(ChatCommand cmd, AgentxTurnSlot slot) {
        if (cmd == null || slot == null) {
            return null;
        }
        synchronized (slot) {
            AgentxTurnSlot.Turn turn = slot.current();
            if (turn == null) {
                return null;
            }
            ExecutionPolicy before = turn.policy();
            AutoCloseable identity = restoreIdentity(turn);
            try {
                ExecutionPolicy now = policyService.policyFor(cmd);
                if (now == null || now.equals(before)) {
                    return before;
                }
                if (!slot.switchPolicy(turn.turnId(), now)) {
                    return before;
                }
                log.info("[PERM] 工具裁决前发现档位已切换 session={} turn={} {} → {}",
                        cmd.getSessionId(), turn.turnId(),
                        before == null ? "null" : before.describe(), now.describe());
                if (!syncDerived(cmd, slot, now)) {
                    slot.switchPolicy(turn.turnId(), before);
                    log.warn("[PERM] 派生状态（含临时 PermissionEngine 反射补丁）同步失败，本轮沿用旧档位 session={}",
                            cmd.getSessionId());
                    return before;
                }
                return now;
            } finally {
                closeIdentity(identity);
            }
        }
    }

    /** 工具裁决在框架弹性线程上跑：还原本轮身份，避免 resolveForTurn 读不到可读智能体而把审批档回落 ask。 */
    private static AutoCloseable restoreIdentity(AgentxTurnSlot.Turn turn) {
        if (turn == null || turn.hooks() == null || turn.hooks().identity() == null) {
            return null;
        }
        return com.wenqu.ai.util.RequestUser.restore(turn.hooks().identity());
    }

    private static void closeIdentity(AutoCloseable identity) {
        if (identity == null) {
            return;
        }
        try {
            identity.close();
        } catch (Exception ignored) {
            com.wenqu.ai.util.RequestUser.clear();
        }
    }

    /** 档位变了之后，刷新缓存里的权限上下文（含临时引擎反射补丁）与 run_code 子调用清单。 */
    private boolean syncDerived(ChatCommand cmd, AgentxTurnSlot slot, ExecutionPolicy now) {
        try {
            // 轮还开着时写者租约被框架占着：只能改内存里的活状态，不能落库。
            // 下一轮开轮时会按相同策略重新落库（AgentxChatFlowService 的 sync 与 AgentxTurnSubmit）。
            if (!new AgentxPermissionContextSync(sessions).syncLive(cmd, now)) {
                return false;
            }
            runCodeService.ensureRunCodeTurn(slot, cmd);
            return true;
        } catch (RuntimeException e) {
            log.warn("[PERM] 档位切换后的派生状态同步失败 session={}: {}",
                    cmd.getSessionId(), e.toString());
            return false;
        }
    }

    /**
     * 用 {@code onActing} 的 {@code RuntimeContext} 里那份 {@code AgentState}（工具执行器实际读的活状态）
     * 再对齐一次权限上下文与工具面激活集。
     *
     * <p>为什么不能只用 {@code agent.getDelegate().getAgentState(uid,sid)}：实测它在活轮里
     * 不是 {@code RuntimeContext.getAgentState()} 的同一个对象，改前者工具执行器看不到
     * （会报 {@code Unauthorized tool call}）。这里拿调用方递来的那份状态改。
     */
    void alignActingState(ChatCommand cmd, AgentxTurnSlot slot, AgentState state, ExecutionPolicy policy) {
        if (cmd == null || state == null || policy == null) {
            return;
        }
        try {
            String uid = cmd.getUserId() == null || cmd.getUserId().isBlank() ? "guest" : cmd.getUserId();
            var agent = sessions.agentOf(uid, cmd.getSessionId());
            if (agent == null) {
                return;
            }
            PermissionContextState expected = AgentxPermissions.contextOf(policy,
                    cmd.getGuestMcpServers(), agent.getToolkit(), AgentxTextUtil.canInteract(cmd));
            if (!expected.equals(state.getPermissionContext())) {
                state.setPermissionContext(expected);
            }
            List<String> problems = sessions.applyToolSurfaceToState(state, cmd,
                    surfaceService.turnGroupedNames(cmd, policy), policy);
            for (String problem : problems) {
                log.warn("[PERM] 活状态工具面同步问题 session={}: {}", cmd.getSessionId(), problem);
            }
        } catch (RuntimeException e) {
            log.warn("[PERM] 活状态权限上下文/工具面对齐失败 session={}: {}",
                    cmd.getSessionId(), e.toString());
        }
    }
}
