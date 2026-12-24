package com.wenqu.ai.agentx;

import java.util.List;
import java.util.Map;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.permission.ExecutionPolicy;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.knowledge.KnowledgeRetrievalTool;
import com.wenqu.ai.util.RequestUser;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;

/**
 * 问渠领域能力 → 框架工具的挂载点。
 * <p>框架没有问渠这套多路召回（向量+关键词+重排+库界+引用编号），所以检索链<b>不重造也不重写</b>：
 * 直接把现有 {@link KnowledgeRetrievalTool} 挂成框架的一等工具，工具本体、检索开关覆盖、降级登记
 * 全部沿用同一份实现。这里只负责按「这一轮」把库界与引用池接上。
 */
@Component
public class WenquAgentxTools extends WenquAgentxToolsApiC {

    private final WenquAgentxRunCodeService runCodeService;
    private final AgentxLivePolicy livePolicy;

    public WenquAgentxTools(WenquAgentxBindings bindings, WenquAgentxPolicyService policyService,
                            WenquAgentxPoolFactory poolFactory, WenquAgentxTurnFactory turnFactory,
                            WenquAgentxRunCodeService runCodeService, WenquAgentxCallerSupport callerSupport,
                            WenquAgentxToolMounter mounter, WenquAgentxToolCatalog toolCatalog,
                            WenquAgentxToolSurfaceService surfaceService,
                            WenquAgentxSubagentService subagentService, AgentxLivePolicy livePolicy) {
        super(bindings, policyService, poolFactory, turnFactory, runCodeService, callerSupport, mounter,
                toolCatalog, surfaceService, subagentService);
        this.runCodeService = runCodeService;
        this.livePolicy = livePolicy;
    }

    @PostConstruct
    void bindRunCodeTools() {
        runCodeService.bindTools(this);
    }

    /**
     * 工具子调用（run_code 内）裁决前按会话当前档位对齐本轮策略（见 {@link AgentxLivePolicy}）。
     * <p>主对话轮的工具调用由 {@code AgentxFrameworkToolGate} 刷新；这条是脚本内部子调用那条路。
     */
    public ExecutionPolicy refreshLivePolicy(ChatCommand cmd, AgentxTurnSlot slot) {
        return livePolicy.refresh(cmd, slot);
    }

    /**
     * 本轮的「落点」四件套：会话号 + 使用者 + 轮号 + 工具大输出外溢的回收队列。
     * <p>为什么单独立一个类型：任务清单要按轮留痕（{@code turnId}）、外溢要挂回收尾那一刻的
     * 工具卡（{@code spills}），这些都是「这一轮」的东西，而框架的工具在弹性线程上跑、
     * 也没有 {@code TurnState} 这样的状态袋，只能按轮显式传进来——藏进单例就是别人的轮串到这一轮。
     * <p>{@code userId} 也必须显式带：{@code RequestUser} 是 ThreadLocal，在框架的弹性线程上读出来
     * 是 SYSTEM，留痕就会记到 SYSTEM 头上。
     */
    public record TurnHooks(String sessionId, String userId, String modelRef,
                            java.util.function.Supplier<String> turnId,
                            java.util.concurrent.ConcurrentLinkedQueue<String> spills,
                            com.wenqu.ai.agent.subagent.SubAgentConsultService.Ledger consultLedger,
                            RequestUser.Snapshot identity,
                            Map<String, String> overrides, Map<String, String> userOverrides,
                            RunCodeHolder runCode, StepTrack step, InfraTrack infra,
                            /** 本轮用户原始问题：追问改写要拿它对齐「用户到底在问什么」 */
                            String question,
                            /** 最近 3 轮对话（懒加载：本轮不检索就不读库；null=读取失败） */
                            java.util.function.Supplier<List<Map<String, Object>>> recentHistory) {
    }

    /**
     * 本轮「基建故障上报」的登记处：沙盒/子调用没通（不是命令跑失败）时，工具经
     * {@code CTX_INFRA_ERROR_SINK} 把工具名与故障文本记到这里，引擎在紧接着的那次
     * {@code tool/result} 定性时取走（取走即清）——该工具卡因此落成 error，而不是
     * 框架给出的绿色成功。每轮随 {@link TurnHooks} 新建，轮界即清空。
     */
    public static final class InfraTrack {
        private final java.util.concurrent.ConcurrentHashMap<String, String> notes =
                new java.util.concurrent.ConcurrentHashMap<>();

        public void mark(String toolName, String note) {
            notes.put(toolName, note == null ? "" : note);
        }

        /** 取走该工具的基建故障标记；没有返回 null。 */
        public String take(String toolName) {
            return toolName == null ? null : notes.remove(toolName);
        }
    }

    /**
     * 本轮「当前在做清单第几项」的活状态（-1 = 还没开始/没有清单）。
     * <p>写入口只有 {@code writeTodo}（清单里唯一标成 doing 的那一项就是当前步骤），读它的是工具卡下发
     * （{@code tool_status} 的 {@code stepId}）。有了它，执行详情才能把工具与产物稳定归到某一步，
     * 而不是按调用顺序猜——猜一次就会串步一次。
     * <p>刻意与 {@link RunCodeHolder} 一样是可变对象：清单在工具线程上写，工具卡在流水线线程上读。
     */
    public static final class StepTrack {
        private volatile int index = -1;

        public int index() {
            return index;
        }

        void index(int value) {
            this.index = value;
        }
    }

    /**
     * 本轮的 run_code 子调用运行时句柄。
     * <p>为什么可变而不是塞进 {@link TurnHooks}：可调用清单要等各族工具挂完才知道（装配期最后一件事），
     * 而 hooks 在装配之前就建好了；引擎在 {@code run_code} 起头/收尾时读它，读不到就是本轮没挂这把工具。
     */
    public static final class RunCodeHolder {
        private volatile com.wenqu.ai.agent.runcode.RunCodeTurn turn;

        public com.wenqu.ai.agent.runcode.RunCodeTurn turn() {
            return turn;
        }

        void turn(com.wenqu.ai.agent.runcode.RunCodeTurn value) {
            this.turn = value;
        }
    }

    /**
     * 一位可派遣助手的登记：框架的 {@code agent_id}（逐字=问渠智能体 id）、给模型看的那一行说明、
     * 以及每次派遣现造一个子轮实现体的口子。
     */
    public record SubagentTarget(String agentId, String description,
                                 java.util.function.Function<String, io.agentscope.core.agent.Agent> factory) {
    }

    /** 知识检索工具：命中块当场注册进本轮引用池并拿到真实编号，正文据此标 [N]。 */
    public record KnowledgeTools(KnowledgeRetrievalTool delegate,
                                 ConfigService configService,
                                 AgentxTurnSlot slot) {

        /**
         * 追问改写生产开关：A3 评估（2026-11-16）在当前样本上未证实 recall@5 增益（0.693→0.693），
         * 拍板默认关闭。调试端点 `/debug/retrieval` 与 `/eval/followup` 仍直接调用改写器做测量；
         * 要重新启用时把这里改成 true（并确认真实流量评估结论）。
         */
        private static final boolean KNOWLEDGE_REWRITE_ENABLED = false;

        @Tool(name = "search_knowledge", readOnly = true,
                description = "精确检索知识库，返回与查询相关的知识片段（含章节路径、标题、正文）。当现有信息不足以回答、或需要核对知识库中具体功能/字段/步骤/报错处理时调用。")
        public String searchKnowledge(
                @ToolParam(name = "query", description = "检索知识库的关键词或短语，越精准越好，可含功能名/字段名/操作对象") String query,
                @ToolParam(name = "topK", required = false, description = "返回结果条数（1~5，默认 5）") Integer topK) {
            // 身份快照、配置覆盖、库界与引用注册器都按<b>本次调用</b>从槽位取：
            // 实例按会话常驻，建实例时捕获的那一份只属于第一轮。
            AgentxTurnSlot.Turn t = slot.require();
            TurnHooks hooks = t.hooks();
            // 先记账再检索：零命中也算「本轮查过知识库」，并记下库范围——
            // 未命中问题要按库归属，否则库洞察会把别的库没答上来的问题算到当前库头上
            t.pool().markRetrievalAttempted(t.scope() == null ? null : t.scope().kbIds());
            // 弹性线程复用：身份必须在 finally 复原。刻意不用 try-with-resources——AutoCloseable.close()
            // 声明受检异常，而 @Tool 方法是被反射调用的，签名不该往外抛 Exception
            AutoCloseable identityHandle = RequestUser.restore(hooks.identity());
            try {
                Map<String, String> prev = configService.currentOverrides();
                Map<String, String> prevUser = configService.currentUserOverrides();
                configService.putOverrides(hooks.overrides());
                configService.putUserOverrides(hooks.userOverrides());
                try {
                    // 本轮原问题用于多问诊断/分解；改写仍由 KNOWLEDGE_REWRITE_ENABLED 控制，默认关时不调改写器。
                    // context 构造与该开关解绑，否则关闭状态下拿不到 question（见详细实施计划 §0 第 4 条）。
                    return delegate.searchKnowledge(query, topK, t.scope(), t.pool().registrar(),
                            new KnowledgeRetrievalTool.TurnQueryContext(
                                    hooks.question(), hooks.modelRef(), hooks.userId(),
                                    hooks.sessionId(), hooks.recentHistory(), KNOWLEDGE_REWRITE_ENABLED));
                } finally {
                    configService.clearOverride();
                    configService.clearUserOverrides();
                    if (!prev.isEmpty()){ configService.putOverrides(prev); }
                    if (!prevUser.isEmpty()){ configService.putUserOverrides(prevUser); }
                }
            } finally {
                try {
                    identityHandle.close();
                } catch (Exception e) {
                    RequestUser.clear();
                }
            }
        }
    }

}
