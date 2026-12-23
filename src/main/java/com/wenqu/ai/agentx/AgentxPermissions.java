package com.wenqu.ai.agentx;

import com.wenqu.ai.agent.permission.ExecutionPolicy;
import com.wenqu.ai.agent.permission.PermissionPreset;
import io.agentscope.core.permission.PermissionBehavior;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionMode;
import io.agentscope.core.permission.PermissionRule;

/**
 * 问渠权限档位 → AgentScope 权限系统。
 * <p>翻的是<b>档位语义</b>，不是再造一层判定：档位的解析仍只有
 * {@code PermissionPolicyResolver}（经 {@code ToolAssemblyService.resolvePermissionPolicy}）一处，
 * 它同时喂给问答侧的执行守卫与框架侧的权限系统，两边读同一份 {@link ExecutionPolicy}。
 * <p>三档映射（刻意不映射成 BYPASS）：
 * <ul>
 *   <li>{@code research 只读调研} → {@code EXPLORE}：只读面，写操作与有副作用工具本来就不该出现；</li>
 *   <li>{@code standard 常规} → {@code DEFAULT}：按工具自报的性质决定要不要问人；</li>
 *   <li>{@code autonomous 全自主} → {@code DONT_ASK}：不再问人，但 {@code checkPermissions} <b>照跑</b>。</li>
 * </ul>
 * 之所以不用 {@code BYPASS}：那是连检查一起跳过，等于把「管理员已经把某一档禁掉的能力」在这个
 * 运行时里放回给模型——档位收紧必须与「该能力不存在」不可区分，这条口径与问答侧一致。
 */
public final class AgentxPermissions {

    private AgentxPermissions() {
    }

    /** 档位 → 框架权限模式（null 策略按最保守的只读档）。 */
    public static PermissionMode modeOf(ExecutionPolicy policy) {
        if (policy == null || policy.preset() == null){ return PermissionMode.EXPLORE; }
        return switch (policy.preset()) {
            case RESEARCH -> PermissionMode.EXPLORE;
            case STANDARD -> PermissionMode.DEFAULT;
            // 完全权限档默认 DONT_ASK（不问人）；显式选了「执行前确认」时回到 DEFAULT——
            // DONT_ASK 下框架 defaultDecisionAsk 会直接 DENY，显式 ask 既问不了人还会把工具拒掉
            case AUTONOMOUS -> AgentxApprovalRules.asksHuman(policy)
                    ? PermissionMode.DEFAULT : PermissionMode.DONT_ASK;
        };
    }

    /**
     * 档位 → 框架权限模式（游客 MCP 授权名单感知版）。
     * <p>游客轮带非空授权名单时把 EXPLORE 提到 DEFAULT：框架的 EXPLORE 对非只读工具是
     * <b>无条件拒</b>（{@code checkExploreMode} 只看 {@code isReadOnly}，不认 allow 规则），
     * 名单工具挂上了也永远调不动。提到 DEFAULT 后判定回落到
     * {@link SpringAiToolAdapter#checkPermissions}——挂载面没变（游客只挂 guestAllowed
     * 描述符工具 + 名单内 MCP），既有工具在两种模式下判定一致（装配期已把要等人的
     * 描述符工具全部收掉），名单内 MCP 按「发布者预批」免审批放行。名单为空的游客轮
     * 行为逐字不变。
     */
    public static PermissionMode modeOf(ExecutionPolicy policy, java.util.Set<String> guestMcpAllow) {
        if (guestMcpAllow != null && !guestMcpAllow.isEmpty()
                && policy != null && policy.preset() == PermissionPreset.RESEARCH) {
            return PermissionMode.DEFAULT;
        }
        return modeOf(policy);
    }

    /**
     * 按名黑名单落成框架的 deny 规则（MCP 那族没有静态描述符，只能按名字判，这条与问答侧同口径）。
     * <p>{@code ask} 规则不在这里生成：要不要问人取决于「这个工具本轮挂没挂、登记过没有」，
     * 那份判据在 {@code ToolRegistry#requiresApproval} 上，由工具自己带进
     * {@link SpringAiToolAdapter#checkPermissions}，避免这里再抄一份登记表面。
     */
    public static PermissionContextState contextOf(ExecutionPolicy policy) {
        return contextOf(policy, null, null);
    }

    /** 同上，游客轮带授权名单时按名单感知版选模式（见 {@link #modeOf(ExecutionPolicy, java.util.Set)}）。 */
    public static PermissionContextState contextOf(ExecutionPolicy policy, java.util.Set<String> guestMcpAllow) {
        return contextOf(policy, guestMcpAllow, null);
    }

    /**
     * 同上，并带上本轮工具表（{@code Toolkit#getToolNames()}）。
     * <p>框架原生工具（{@code session_search}、{@code search_knowledge}、{@code goal_*}、平台工具等）的
     * {@code checkPermissions} 默认是 passthrough，框架 {@code PermissionEngine} 在无匹配 allow 规则时落到
     * 默认确认（DEFAULT→ASK），DONT_ASK 下则直接拒——智能体上设的「自动执行」与「完全权限」档因此管不到它们。
     * 历史补丁（AskUserTool / ReadImageTool / AgentxNativeToolGuard / SpringAiToolAdapter）都是这一处缺口的局部修补。
     * <p>审批档为免确认（非 ask，含自动执行/禁用/完全权限档默认值）时，这里把工具表与框架原生名单落成
     * ALLOW 规则，免确认语义对所有工具一致；按名禁用（DENY 规则）仍先裁，只读档仍由 EXPLORE 先裁，
     * 污点护栏的 safety 确认由工具自身的 {@code checkPermissions} 先给出，不会被 allow 规则吞掉。
     * <p><b>免确认名单由工具自己声明，不问渠维护名单</b>：遍历本轮工具表，逐把探测它的
     * {@code checkPermissions}——返回 {@link PermissionBehavior#PASSTHROUGH} 才表示工具把决定权交给框架默认分支，
     * 这类才需要问渠在免确认档补 ALLOW；返回 ASK/DENY/ALLOW 的工具已有自己的主张，问渠一律尊重。
     * 于是 {@code plan_exit} 恒返回 ASK（深度执行计划卡）自动不会被吞，框架新增/改名任何工具都按自身声明
     * 自动适配，不再需要「先全发再按名摘」这类名单补丁——那才是新增一把恒 ASK 工具就破功的根源。
     */
    public static PermissionContextState contextOf(ExecutionPolicy policy, java.util.Set<String> guestMcpAllow,
                                                   io.agentscope.core.tool.Toolkit toolkit) {
        return contextOf(policy, guestMcpAllow, toolkit, true);
    }

    /**
     * 同上，并区分本轮是否存在可应答的人：团队成员/后台轮没有审批通道，ask 档下不能给 passthrough
     * 工具补 ASK 规则（否则 claimTask 等团队内部动作会逐次弹卡并挂死），改按免确认口径补 ALLOW，
     * 需要确认的外部工具由各自的 checkPermissions 在 approvalCanAsk=false 时拒绝/不挂。
     */
    public static PermissionContextState contextOf(ExecutionPolicy policy, java.util.Set<String> guestMcpAllow,
                                                   io.agentscope.core.tool.Toolkit toolkit, boolean canAskHuman) {
        PermissionMode mode = modeOf(policy, guestMcpAllow);
        PermissionContextState.Builder builder = PermissionContextState.builder().mode(mode);
        if (policy != null && policy.deny() != null) {
            for (String name : policy.deny()) {
                if (name == null || name.isBlank()){ continue; }
                builder.addDenyRule(name, new PermissionRule(name, null, PermissionBehavior.DENY, "wenqu-tier"));
            }
        }
        if (toolkit != null) {
            // 探测上下文只有「即将下发的 mode」：各工具 checkPermissions 读的正是 mode，规则此时还没生成
            PermissionContextState probe = PermissionContextState.builder().mode(mode).build();
            boolean allowAll = noConfirmation(policy) || !canAskHuman;
            // ask 档显式补 ASK 规则：没有规则时上下文 isTrivial，框架会跳过 PermissionEngine 直调
            // 工具的 checkPermissions，passthrough 被当「无意见」放行、不弹卡。补了 ASK 规则让上下文非
            // trivial，框架才走完整判定链、按 askRules 弹卡。只读档（EXPLORE）不加——它自己按只读位裁。
            boolean askAll = canAskHuman && !allowAll && mode == PermissionMode.DEFAULT;
            if (allowAll || askAll) {
                for (String name : toolkit.getToolNames()) {
                    io.agentscope.core.tool.AgentTool tool = toolkit.getTool(name);
                    if (!(tool instanceof io.agentscope.core.tool.ToolBase base)){ continue; }
                    if (declaresOwnDecision(base, probe)){ continue; }
                    if (allowAll) {
                        builder.addAllowRule(name,
                                new PermissionRule(name, null, PermissionBehavior.ALLOW, "wenqu-tier"));
                    } else {
                        builder.addAskRule(name,
                                new PermissionRule(name, null, PermissionBehavior.ASK, "wenqu-tier"));
                    }
                }
            }
        }
        return builder.build();
    }

    /**
     * 这把工具是否已自带权限主张（非 passthrough）——自带则问渠不补 ALLOW，尊重它。
     * <p>探测失败按「自带主张」处理：不补 ALLOW，落框架默认分支（安全侧，最多多问一次，绝不静默放行）。
     */
    private static boolean declaresOwnDecision(io.agentscope.core.tool.ToolBase tool,
                                               PermissionContextState probe) {
        try {
            io.agentscope.core.permission.PermissionDecision d =
                    tool.checkPermissions(java.util.Map.of(), probe).block();
            return d != null && d.getBehavior() != PermissionBehavior.PASSTHROUGH;
        } catch (RuntimeException e) {
            return true;
        }
    }

    /**
     * 本轮是否「免确认」——与 {@link AgentxApprovalRules#asksHuman} 严格互补：只有生效的审批档为
     * {@code ask} 才要逐次确认（显式设置优先于预设建议值；完全权限档显式 ask 也走确认）。
     * <p>auto/空白/off（禁用）都算免确认：禁用档的副作用族（沙盒/MCP）在装配期就不挂，其余工具不应在
     * 「禁用」或「自动执行」档下冒确认卡；off 下逐次确认闸本身也不会弹卡（{@code ApprovalGate} 只在 ask 时判）。
     */
    static boolean noConfirmation(ExecutionPolicy policy) {
        return policy != null && !AgentxApprovalRules.asksHuman(policy);
    }
}
