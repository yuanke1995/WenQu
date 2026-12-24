package com.wenqu.ai.agentx;

import java.util.List;
import java.util.Set;
import org.springframework.ai.tool.ToolCallback;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.permission.ExecutionPolicy;
import com.wenqu.ai.engine.RunChannel;
import com.wenqu.ai.service.knowledge.KnowledgeRetrievalTool;

/**
 * 一条会话的「当前轮」槽位（会话级上下文）。
 *
 * <p><b>为什么必须有它</b>：框架实例（{@link io.agentscope.harness.agent.HarnessAgent}）按
 * {@code (userId, sessionId)} 常驻，工具表在 <b>build 期</b>就定死了。而引用池、通道、轮号、
 * 咨询台账、外溢队列、配置覆盖这些全是<b>一轮</b>的东西——建实例时把它们捕进工具闭包，实例一复用，
 * 第二轮起工具写的就是上一轮的池子：命中注册不进来（引用全被自检判越界剔除）、
 * 咨询事件发到已收口的通道、清单/台账挂到别的轮号上。
 *
 * <p><b>为什么是这个形状</b>：实例只在 build 期建一次，工具可以安全捕获<b>本会话</b>的这个槽位
 * （槽位随会话常驻，不随轮变），但每次工具调用都现读 {@link #current()} ——
 * 引擎在 {@code submit} 之前 {@link #begin(Turn)}，这一轮收口时 {@link #end(String)}。
 * 与 {@link AgentxStepBudget#beginTurn}、{@link AgentxFrameworkToolGate} 的「实例常驻、按轮重置」
 * 是同一套做法，不是另造一层运行时。
 *
 * <p><b>为什么不把状态塞进 {@code AgentState}</b>：那是框架会 checkpoint、会跨进程恢复的会话状态；
 * 引用池里有 SseEmitter 与请求作用域对象，落进 state store 既是泄漏也是脏数据。这里的槽位只活在进程内。
 *
 * <p><b>并发口径</b>：同一条会话同一时刻只有一轮（问答侧有轮级互斥），槽位按会话一个。
 * {@link #end(String)} 只清「自己那一轮」，旧轮的 {@code finally} 不会把新轮清掉；
 * 线程间通过 {@code volatile} 发布，工具在弹性线程上总能看见本轮最新的一份。
 */
public final class AgentxTurnSlot {

    /**
     * 本轮的完整落点。除档位外都是一轮内不变的引用：换轮整份换，不允许逐字段改。
     * <p>
     * 档位是唯一的例外：用户中途切档要「下一次工具调用就生效」（与 DSH 同口径），
     * 所以 {@link #policy} 是 volatile，允许本轮内换一份新的 {@link ExecutionPolicy}；
     * 执行守卫、工具闸、脚本子调用每次调用现读，下一调用即按新档位判。
     */
    public static final class Turn {
        private final String turnId;
        private final WenquSourcePool pool;
        private final RunChannel channel;
        private final WenquAgentxTools.TurnHooks hooks;
        private volatile ExecutionPolicy policy;
        private final KnowledgeRetrievalTool.KbScope scope;
        private final AgentxTaint taint;
        private final ChatCommand cmd;

        /** 测试与无命令来源的旧构造（不带 cmd 的轮不可做中途换档）。 */
        public Turn(String turnId, WenquSourcePool pool, RunChannel channel,
                    WenquAgentxTools.TurnHooks hooks, ExecutionPolicy policy,
                    KnowledgeRetrievalTool.KbScope scope, AgentxTaint taint) {
            this(turnId, pool, channel, hooks, policy, scope, taint, null);
        }

        public Turn(String turnId, WenquSourcePool pool, RunChannel channel,
                    WenquAgentxTools.TurnHooks hooks, ExecutionPolicy policy,
                    KnowledgeRetrievalTool.KbScope scope, AgentxTaint taint, ChatCommand cmd) {
            this.turnId = turnId;
            this.pool = pool;
            this.channel = channel;
            this.hooks = hooks;
            this.policy = policy;
            this.scope = scope;
            this.taint = taint;
            this.cmd = cmd;
        }

        public String turnId() {
            return turnId;
        }

        public WenquSourcePool pool() {
            return pool;
        }

        public RunChannel channel() {
            return channel;
        }

        public WenquAgentxTools.TurnHooks hooks() {
            return hooks;
        }

        public ExecutionPolicy policy() {
            return policy;
        }

        public KnowledgeRetrievalTool.KbScope scope() {
            return scope;
        }

        public AgentxTaint taint() {
            return taint;
        }

        /** 建这一轮时的命令：中途换档要按同一份上下文重算策略（档位来源、继承审批档、成员封顶）。 */
        public ChatCommand cmd() {
            return cmd;
        }

        /** 只由 {@link AgentxTurnSlot#switchPolicy} 在本轮开关内调用；volatile 发布给所有工具线程。 */
        private void updatePolicy(ExecutionPolicy next) {
            this.policy = next;
        }
    }

    /**
     * 建实例时才能确定、且跨轮稳定的工具面：脚本子调用的原始回调清单与 MCP 工具名。
     * <p>它们随工具表在 build 期固定；每轮只是拿这份清单重新装一个
     * {@code RunCodeTurn}（轮号、通道、台账都是当轮的）。
     */
    public record Surface(List<ToolCallback> rawCallbacks, Set<String> mcpToolNames,
                          boolean runCodeMounted) {
        public static Surface empty() {
            return new Surface(List.of(), Set.of(), false);
        }
    }

    private volatile Turn current;
    private volatile Surface surface = Surface.empty();

    /**
     * 实例装配时是否注入了工作区记忆（.wenqu/MEMORY.md）。build 期定，随实例跨轮稳定：
     * 记忆注入是持久注入面，本轮一开场就应按「已读过可编辑资料」处理，后续破坏性命令要确认。
     */
    private volatile boolean workspaceMemoryTainted = false;

    public void noteWorkspaceMemoryTainted(boolean tainted) {
        this.workspaceMemoryTainted = tainted;
    }

    public boolean workspaceMemoryTainted() {
        return workspaceMemoryTainted;
    }

    /** 本轮档位（chat/workspace）：排障与 tokens 账本用，由引擎在开轮前登记。 */
    private volatile String profile;

    public void noteProfile(String value) {
        this.profile = value;
    }

    public String profile() {
        return profile;
    }

    /** 本轮因本机执行器离线退回云端的提示：开轮时记下，收尾确认真用过文件/命令能力再发出。 */
    private volatile String workspaceFallbackNotice;

    public void noteWorkspaceFallback(String notice) {
        this.workspaceFallbackNotice = notice;
    }

    public String workspaceFallbackNotice() {
        return workspaceFallbackNotice;
    }

    /** 本轮是否有活跃目标（用户插话轮也会置真）；目标工具只在此时下发，普通问答不常驻。 */
    private volatile boolean goalActive;

    public void noteGoalActive(boolean value) {
        this.goalActive = value;
    }

    public boolean goalActive() {
        return goalActive;
    }

    /**
     * 这个会话实例的工具表（build 期由引擎登记）。
     * <p>为什么放槽位而不是 {@link Surface}：{@code Surface} 在 {@code frameworkTools} 里绑，
     * 那一刻 Toolkit 还没建出来；而工具表与它一样是<b>随实例跨轮稳定</b>的一份，读它的只有一件事——
     * 「脚本子调用要把框架申报只读的那几把也纳进名册」。
     */
    private volatile io.agentscope.core.tool.Toolkit toolkit;

    public void noteToolkit(io.agentscope.core.tool.Toolkit toolkit) {
        this.toolkit = toolkit;
    }

    public io.agentscope.core.tool.Toolkit toolkit() {
        return toolkit;
    }

    /** 此刻进行中的那一轮；没有（轮间空档/已收口）返回 null。 */
    public Turn current() {
        return current;
    }

    /**
     * 取本轮落点；轮已结束仍被调用说明工具在收口之后才跑到（或装配与执行断线），
     * 这里明确失败而不是回落到上一轮——回落到旧池子正是这套 bug 的原始形态。
     */
    public Turn require() {
        Turn t = current;
        if (t == null){ throw new IllegalStateException("本轮已结束：工具调用没有可用的轮上下文"); }
        return t;
    }

    public boolean active() {
        return current != null;
    }

    public void begin(Turn turn) {
        this.current = turn;
        this.profile = null;
        this.goalActive = false;
        this.workspaceFallbackNotice = null;
    }

    /**
     * 同一轮内换档：只在本轮仍是这一 {@code turnId} 时改（轮已收口或已换轮返回 false）。
     * <p>
     * 换的是同一份 {@link Turn} 上的 volatile 字段而不是替换对象——工具闭包与脚本子调用
     * 捕获的都是这一个对象，替换对象只会让它们继续看旧档位。
     *
     * @return true=本轮仍在且档位已按新策略发布；false=这轮已不在（调用方不要再去写框架状态）
     */
    public synchronized boolean switchPolicy(String turnId, ExecutionPolicy next) {
        Turn t = current;
        if (t == null || next == null || turnId == null || !turnId.equals(t.turnId())) {
            return false;
        }
        t.updatePolicy(next);
        return true;
    }

    /**
     * 收口。只清匹配的这一轮：同一条会话若已经开了新轮（极端并发下），旧轮的 finally 不许误清。
     */
    public void end(String turnId) {
        Turn t = current;
        if (t != null && (turnId == null || turnId.equals(t.turnId()))) {
            current = null;
        }
    }

    /** 建实例时登记一次工具面；重建实例会重新登记（旧实例随之关闭）。 */
    public void bindSurface(Surface value) {
        this.surface = value == null ? Surface.empty() : value;
    }

    public Surface surface() {
        return surface;
    }
}
