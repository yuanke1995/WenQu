package com.wenqu.ai.agentx;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import com.wenqu.ai.agent.chat.ChatCommand;
import io.agentscope.core.state.AgentState;
import lombok.extern.slf4j.Slf4j;

/**
 * 会话工具面的组激活集管理（从 {@link FrameworkSessions} 抽出的协作者）。
 *
 * <p>每轮把「问渠管的这张面」写成框架的组激活集，并与老装配判据双跑比对；框架自带的沙盒文件/命令工具
 * 在 build 之后才进工具表，这里就地补建一把一组的 EXTERNAL 组，档位收紧才能在模型工具表上生效。
 * 实例查找通过 {@code heldLookup} 回调注入，不持有会话实例本身。
 */
@Slf4j
public class FrameworkToolSurface {

    /** 每条常驻会话「交给组管理的注册名」：建实例那轮注册进 Toolkit 并建了组的那批名字。 */
    private final Map<String, Set<String>> groupedSurfaces = new ConcurrentHashMap<>();

    /** 按会话键取进程内实例（null=不在本进程）。 */
    private final Function<String, FrameworkSessions.Held> heldLookup;
    /** 会话键（与 FrameworkSessions.key 同口径）。 */
    private final Function<ChatCommand, String> keyOf;

    public FrameworkToolSurface(Function<String, FrameworkSessions.Held> heldLookup,
                                Function<ChatCommand, String> keyOf) {
        this.heldLookup = heldLookup;
        this.keyOf = keyOf;
    }

    /** 登记这条会话本轮建了组的注册名（引擎在 buildAgent 里回调，与 stepBudget 同一套登记口）。 */
    public void noteGroupedSurface(String sessionKey, java.util.Set<String> names) {
        if (sessionKey == null || names == null || names.isEmpty()){ return; }
        groupedSurfaces.put(sessionKey, java.util.Set.copyOf(names));
    }


    /**
     * 把本轮的工具面写成框架的组激活集，并与老装配判据<b>双跑比对</b>（工具面第一刀）。
     *
     * <p><b>为什么每轮都要写</b>：激活集是持久化在会话状态里的（{@code tool_context.activated_groups}），
     * 而实例按会话常驻、换绑重建也不重置它——只在 build 期写一次，第二轮起模型看到的就是上一任配置的
     * 那一份面。{@code initialActiveToolGroups} 只在<b>首次</b>建态时生效，不是每轮的默认值。
     *
     * <p><b>为什么是相对更新</b>：只在<b>问渠管的这张面</b>里增删——名单是建实例那轮按描述符建的组，
     * 加上框架自带的沙盒文件/命令那几把（build 之后才进工具表，这里就地补建一把一组的 EXTERNAL 组）。
     * 框架的技能工具组由它自己按技能激活，整份覆盖会把那些一并关掉。
     *
     * <p><b>写不动时选哪一头</b>：框架拒这次状态写入（事件日志有未结算的工具调用、或快照已过期）时，
     * 这一轮沿用旧面并<b>说出来</b>，而不是静默少一道闸，也不是把整轮打挂。
     *
     * @param allowed 本轮按老装配判据允许的注册名（{@code WenquAgentxTools#turnGroupedNames}）
     * @param policy  本轮执行档位：框架那几把沙盒工具没有描述符，只能按档位与按名黑名单判
     * @return 需要让用户看见的问题；空表=组激活逐字复现了判据
     */
    public java.util.List<String> applyToolSurface(ChatCommand cmd, java.util.Set<String> allowed,
                                                   com.wenqu.ai.agent.permission.ExecutionPolicy policy) {
        return apply(cmd, allowed, policy, true);
    }

    /**
     * 活轮内（工具裁决前）的同一套工具面：只改内存里的 {@code AgentState}，不落库。
     *
     * <p>轮还开着时框架占着会话写租约，{@link #applyToolSurface} 的落库会被拒
     * （{@code Session already has an active writer}）。工具权限引擎下一模型步读的是同一份活状态，
     * 所以只改内存即可；下一轮开轮时 {@link #applyToolSurface} 会重新按档位落库。
     * 这与 {@code AgentxToolSurfaceInspector#hideFromToolSurface}「只改活状态、不落库」同一条口径。
     */
    public java.util.List<String> applyToolSurfaceLive(ChatCommand cmd, java.util.Set<String> allowed,
                                                      com.wenqu.ai.agent.permission.ExecutionPolicy policy) {
        return apply(cmd, allowed, policy, false);
    }

    /**
     * 把工具面写到调用方给的 {@code AgentState} 上（{@code onActing} 的 {@code RuntimeContext}
     * 里那份才是工具执行器实际读的活状态；{@code getAgentState(uid,sid)} 取到的对象在活轮里
     * 不一定是同一份）。只改内存，不落库。
     */
    public java.util.List<String> applyToolSurfaceToState(AgentState state, ChatCommand cmd,
                                                          java.util.Set<String> allowed,
                                                          com.wenqu.ai.agent.permission.ExecutionPolicy policy) {
        return apply(cmd, allowed, policy, false, state);
    }

    private java.util.List<String> apply(ChatCommand cmd, java.util.Set<String> allowed,
                                         com.wenqu.ai.agent.permission.ExecutionPolicy policy,
                                         boolean persist) {
        return apply(cmd, allowed, policy, persist, null);
    }

    private java.util.List<String> apply(ChatCommand cmd, java.util.Set<String> allowed,
                                         com.wenqu.ai.agent.permission.ExecutionPolicy policy,
                                         boolean persist, AgentState stateOverride) {
        String key = keyOf.apply(cmd);
        FrameworkSessions.Held h = heldLookup.apply(key);
        if (h == null || h.agent() == null){ return java.util.List.of(); }
        java.util.Set<String> stored = groupedSurfaces.get(key);
        // 框架自带的沙盒文件/命令工具是 build 之后才进工具表的，也没有问渠描述符：
        // 在这一刻补进同一张组管理面，档位收紧才能在模型的工具表上生效（而不是调用后被拒）。
        io.agentscope.core.tool.Toolkit surfaceToolkit = h.agent().getToolkit();
        java.util.Set<String> managed = new java.util.LinkedHashSet<>(
                stored == null ? java.util.Set.<String>of() : stored);
        java.util.Set<String> frameworkManaged = WenquAgentxTools.groupFrameworkSurface(surfaceToolkit, managed);
        if (managed.isEmpty()){ return java.util.List.of(); }
        String uid = cmd.getUserId() == null || cmd.getUserId().isBlank() ? "guest" : cmd.getUserId();
        // 两组名字两套判据，都不在这里新写：描述符那批问老装配（族开关/三态/游客/档位/黑名单/在场），
        // 框架沙盒那批按档位与黑名单判（判据与档位闸执行期那条同源）。
        java.util.function.Predicate<String> want = name -> frameworkManaged.contains(name)
                ? WenquAgentxTools.tierAllows(policy, surfaceToolkit.getTool(name))
                : (allowed != null && allowed.contains(name));
        java.util.List<String> problems = new java.util.ArrayList<>();
        SurfaceCtx ctx = new SurfaceCtx(h, key, managed, allowed, want, problems);
        java.util.Set<String> activated = writeActivatedGroups(ctx, uid, cmd.getSessionId(), persist, stateOverride);
        if (activated == null){ return problems; }
        verifySurface(ctx, activated);
        verifySurface(ctx, activated);
        return problems;
    }


    /** 工具面同步上下文：会话实例/会话键/组管理集/允许集/是否该挂的判据/问题收集。 */
    private record SurfaceCtx(FrameworkSessions.Held h, String key, java.util.Set<String> managed,
                              java.util.Set<String> allowed, java.util.function.Predicate<String> want,
                              java.util.List<String> problems) {
    }

    /** 双跑比对：框架真正下发给模型的 schema 与老装配判据逐名对齐（别名写错→空组→永远可见的唯一抓点）。 */
    private void verifySurface(SurfaceCtx ctx, java.util.Set<String> activated) {
        FrameworkSessions.Held h = ctx.h();
        String key = ctx.key();
        java.util.Set<String> managed = ctx.managed();
        java.util.Set<String> allowed = ctx.allowed();
        java.util.function.Predicate<String> want = ctx.want();
        java.util.List<String> problems = ctx.problems();
        try {
            io.agentscope.core.tool.Toolkit toolkit = h.agent().getToolkit();
            if (toolkit == null){ return; }
            java.util.Set<String> schemaNames = new java.util.LinkedHashSet<>();
            for (var schema : toolkit.getToolSchemas(activated)) {
                schemaNames.add(schema.getName());
            }
            java.util.List<String> missing = new java.util.ArrayList<>();
            java.util.List<String> extra = new java.util.ArrayList<>();
            for (String name : managed) {
                boolean wanted = want.test(name);
                boolean seen = schemaNames.contains(name);
                if (wanted && !seen){ missing.add(name); }
                if (!wanted && seen){ extra.add(name); }
            }
            reportMismatch(key, missing, extra, problems);
            // 阳性对照：一致也要留一行，否则「没报错」分不清是「比过了」还是「压根没跑到」
            log.info("[agentx] 工具面双跑（session={}）：组管理 {} 把、本轮允许 {} 把、下发工具表 {} 把，{}",
                    key, managed.size(), allowed == null ? 0 : allowed.size(), schemaNames.size(),
                    missing.isEmpty() && extra.isEmpty() ? "一致" : "不一致");
        } catch (RuntimeException e) {
            log.warn("[agentx] 工具面双跑比对未跑成（session={}）：{}", key, e.toString());
        }
    }

    private void reportMismatch(String key, java.util.List<String> missing, java.util.List<String> extra,
                                java.util.List<String> problems) {
        if (missing.isEmpty() && extra.isEmpty()){ return; }
        log.error("[agentx] 工具面双跑不一致（session={}）：应挂未挂={}，不该挂却挂着={}", key, missing, extra);
        if (!missing.isEmpty()) {
            problems.add("这轮有允许的能力没挂上（配置允许、框架工具表里没有）：" + String.join("、", missing));
        }
        if (!extra.isEmpty()) {
            problems.add("这轮有已禁的能力仍出现在工具表里（配置不允许、框架工具表里有）：" + String.join("、", extra));
        }
    }

    /**
     * 把本轮工具面写成组激活集（相对更新，只动问渠管的这张面）；返回最终激活集，
     * null=框架拒了这次状态写入（调用方沿用旧面并如实告知用户）。
     */
    private java.util.Set<String> writeActivatedGroups(SurfaceCtx ctx, String uid, String sessionId,
                                                         boolean persist, AgentState stateOverride) {
        FrameworkSessions.Held h = ctx.h();
        String key = ctx.key();
        java.util.Set<String> managed = ctx.managed();
        java.util.function.Predicate<String> want = ctx.want();
        java.util.List<String> problems = ctx.problems();
        try {
            var state = stateOverride != null
                    ? stateOverride : h.agent().getDelegate().getAgentState(uid, sessionId);
            if (state == null) {
                return null;
            }
            var toolContext = state.getToolContext();
            java.util.Set<String> current = new java.util.LinkedHashSet<>(toolContext.getActivatedGroups());
            java.util.List<String> toAdd = new java.util.ArrayList<>();
            java.util.List<String> toRemove = new java.util.ArrayList<>();
            for (String name : managed) {
                boolean wanted = want.test(name);
                if (wanted && !current.contains(name)){ toAdd.add(name); }
                if (!wanted && current.contains(name)){ toRemove.add(name); }
            }
            if (!toAdd.isEmpty() || !toRemove.isEmpty()) {
                toolContext.replaceActivatedGroups(toRemove, toAdd);
                if (persist) {
                    h.agent().getDelegate().saveAgentState(uid, sessionId);
                }
                log.info("[agentx] 会话 {} 本轮工具面{}：+{} -{}", key,
                        persist ? "" : "（只改活状态）", toAdd, toRemove);
            }
            // 框架返回的是 List：包装成 Set 保持方法契约（调用方按集合做包含判定）
            return new java.util.LinkedHashSet<>(toolContext.getActivatedGroups());
        } catch (RuntimeException e) {
            log.warn("[agentx] 本轮工具面写入失败（session={}）：{}", key, e.toString());
            problems.add("本轮能力面未能按配置收窄（框架拒了这次会话状态写入），已沿用上一轮的工具面");
            return null;
        }
    }
}
