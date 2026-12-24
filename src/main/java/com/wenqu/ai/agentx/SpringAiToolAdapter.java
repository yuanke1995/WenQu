package com.wenqu.ai.agentx;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.agent.permission.ExecutionPolicy;
import com.wenqu.ai.util.UntrustedContent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionDecision;
import io.agentscope.core.permission.PermissionMode;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.tool.ToolBase;
import io.agentscope.core.tool.ToolCallParam;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * Spring AI 的 {@link ToolCallback} → AgentScope 一等工具的适配器。
 * <p>存在的理由：问渠九个工具族（内置/知识/MCP/沙盒/技能/子智能体/待办/联网/产物）现在统一产出
 * {@code ToolCallback}（schema 由 Spring AI 反射 {@code @Tool} 生成，见 {@code ToolRegistry}）。
 * 框架引擎要拿到<b>同一批</b>工具，只该有这一处翻译，而不是把九族各重写成框架注解方法——
 * 重写会立刻造成两套工具定义漂移，而工具名/说明/参数正是审批、黑名单、权限档位共同的判据。
 * <p>继承 {@link ToolBase} 而不是只实现 {@code AgentTool}：工具的副作用性质要落在框架认得的那份
 * {@code readOnly} 标记上，档位（只读档）裁剪才有唯一依据；按名黑名单与本方法里「要不要问人」这两件事
 * 也必须走框架的权限入口——落在校验前置的装配层只决定「模型看不看得见」，看得见而绕过装配的路径仍然存在。
 * <p>身份与本轮配置覆盖的重放不在这里做：由各工具自己按既有约定处理（见 {@code WenquAgentxTools}），
 * 本适配器只负责协议搬运与权限挂载，避免把「一轮的上下文」藏进一个通用组件里。
 */
public final class SpringAiToolAdapter extends ToolBase {

    /**
     * 工具上下文键：本轮框架<b>活</b>的 {@link AgentState}（任务清单的权威存储，见 {@code TodoBridge}）。
     * <p>为什么由本适配器来填：框架自己的工具是靠 {@code @Tool(stateInjected=true)} 让
     * {@code ToolMethodInvoker} 把 {@code RuntimeContext} 上那份 call 级状态绑进方法参数，
     * 而问渠的工具是 Spring AI 的 {@code ToolCallback}，框架不认识它们的签名，绑不进去。
     * 这里是唯一还拿得到 {@code ToolCallParam} 的地方，所以状态也从这里递进 {@code ToolContext}。
     * <p>不能改用 {@code AgentSession.inspect()} 那份代替：它是从会话日志重放出来的<b>只读快照</b>，
     * 改完不回写、也看不到本轮还没收尾时写进去的条目。
     */
    public static final String CTX_AGENT_STATE = "agentscopeAgentState";

    private final ToolCallback callback;
    /** 本次调用的落点（引用注册器/库界/权限档位等 per-call 上下文），刻意不做跨调用静态状态。 */
    private final Supplier<Map<String, Object>> contextSupplier;
    /** 本轮策略：按调用取（实例常驻，轮与轮之间档位可能变）；引擎传 slot 的当前轮，测试可传常量。 */
    private final Supplier<ExecutionPolicy> policy;
    /**
     * 本轮是否要求「执行前问人」（智能体档位的审批模式为 ask 且该工具登记为需要审批）。
     * <p>必须按调用现读：用户中途切档（如完全权限 → 工作区内修改）后下一次工具调用就要按新档位判。
     */
    private final BooleanSupplier approvalRequired;
    /**
     * 框架引擎这条路上「问人」这件事是否真的有人能答。
     * <p>人在回路还没接框架确认事件之前必须为 false：返回 {@code ask} 会挂出一张没人能批的卡，
     * 整轮悬到超时（无正文、无终态）。接上 {@code AgentSession.respond} 后由引擎传 true，
     * 权限判定本身不改。
     */
    private final boolean approvalCanAsk;
    /**
     * 这把工具的返回值是外部数据（MCP 远端结果、沙箱脚本输出）：进上下文前统一加数据声明与信封，
     * 并把本轮标脏——之后破坏性命令/越界写要回到人面前确认。
     * <p>知识检索、联网搜索、@ 文档这几族已在各自工具内部加过信封，不能在这里再包一层。
     */
    private final boolean untrustedResult;
    /** 本轮污点（实例跨轮常驻，调用期现取；可为 null = 不需要标脏）。 */
    private final Supplier<AgentxTaint> taint;
    /**
     * 本会话是否已对这把工具选过「本次会话都允许」（审批卡上的会话级放行）。
     * <p>实例跨轮常驻，所以必须是调用期现读的供应器，不能把某一轮的结果烘进来。
     */
    private final BooleanSupplier sessionApproved;

    /** 固定档位入口（测试与「实例只活一轮」的调用方用）：等价于 {@code () -> policy}。 */
    public SpringAiToolAdapter(ToolCallback callback, boolean readOnly,
                               Supplier<Map<String, Object>> contextSupplier,
                               ExecutionPolicy policy, boolean approvalRequired, boolean approvalCanAsk) {
        this(callback, readOnly, contextSupplier, () -> policy, approvalRequired, approvalCanAsk);
    }

    public SpringAiToolAdapter(ToolCallback callback, boolean readOnly,
                               Supplier<Map<String, Object>> contextSupplier,
                               Supplier<ExecutionPolicy> policy, boolean approvalRequired,
                               boolean approvalCanAsk) {
        this(callback, readOnly, contextSupplier, policy, approvalRequired, approvalCanAsk,
                false, null);
    }

    public SpringAiToolAdapter(ToolCallback callback, boolean readOnly,
                               Supplier<Map<String, Object>> contextSupplier,
                               Supplier<ExecutionPolicy> policy, boolean approvalRequired,
                               boolean approvalCanAsk, boolean untrustedResult,
                               Supplier<AgentxTaint> taint) {
        this(callback, readOnly, contextSupplier, policy, approvalRequired, approvalCanAsk,
                untrustedResult, taint, () -> false);
    }

    public SpringAiToolAdapter(ToolCallback callback, boolean readOnly,
                               Supplier<Map<String, Object>> contextSupplier,
                               Supplier<ExecutionPolicy> policy, boolean approvalRequired,
                               boolean approvalCanAsk, boolean untrustedResult,
                               Supplier<AgentxTaint> taint,
                               BooleanSupplier sessionApproved) {
        this(callback, readOnly, contextSupplier, policy, () -> approvalRequired, approvalCanAsk,
                untrustedResult, taint, sessionApproved);
    }

    /**
     * 按调用现取「本轮要不要问人」的入口：切档后下一次工具调用即读新档位，
     * 不能把建实例那一刻的布尔值烘进来（否则放宽/收紧都要等下一轮）。
     */
    public SpringAiToolAdapter(ToolCallback callback, boolean readOnly,
                               Supplier<Map<String, Object>> contextSupplier,
                               Supplier<ExecutionPolicy> policy, BooleanSupplier approvalRequired,
                               boolean approvalCanAsk, boolean untrustedResult,
                               Supplier<AgentxTaint> taint,
                               BooleanSupplier sessionApproved) {
        super(callback.getToolDefinition().name(), callback.getToolDefinition().description(),
                schemaOf(callback), readOnly, true, false, null, false, false);
        this.callback = callback;
        this.contextSupplier = contextSupplier;
        this.policy = policy;
        this.approvalRequired = approvalRequired;
        this.approvalCanAsk = approvalCanAsk;
        this.untrustedResult = untrustedResult;
        this.taint = taint;
        this.sessionApproved = sessionApproved;
    }

    /** 入参 schema：Spring AI 那份 JSON 直接 parse 成框架要的 Map；不是合法 JSON 就当场抛，别静默给个空表。 */
    private static Map<String, Object> schemaOf(ToolCallback callback) {
        String schema = callback.getToolDefinition().inputSchema();
        if (schema == null || schema.isBlank()){ return Map.of("type", "object", "properties", Map.of()); }
        try {
            return JSON.parseObject(schema, Map.class);
        } catch (Exception e) {
            throw new IllegalStateException("工具 " + callback.getToolDefinition().name()
                    + " 的 inputSchema 不是合法 JSON: " + truncate(schema), e);
        }
    }

    /**
     * 本轮权限档位对本次调用的裁决，读的是问答侧同一份 {@link ExecutionPolicy}。
     * <p>没有档位一律拒绝（fail-closed）：框架引擎的调用路径上没有本轮状态对象，
     * 忘记传档位是最容易犯的错，而它的默认后果不该是「放行」。
     * <p><b>这里不判只读档</b>：档位的「只读」语义由框架权限引擎按工具申报的 {@code readOnly}
     * 决定（{@code PermissionEngine#checkExploreMode}：只读放行、非只读拒），引擎在调用本方法之前就
     * 裁完了。问渠再判一遍就是第二套口径——漏判的后果是把检索与联网这类读类能力当成写操作拒掉，
     * 而模型那边只看得到一次没有理由的失败。
     */
    @Override
    public Mono<PermissionDecision> checkPermissions(Map<String, Object> input, PermissionContextState context) {
        ExecutionPolicy current = policy == null ? null : policy.get();
        if (current == null) {
            return Mono.just(PermissionDecision.deny("本轮未解析权限档位，已按最保守处理：" + getName()));
        }
        // 按名禁用已经由框架 PermissionContextState 的 DENY 规则在调用本方法之前裁掉；
        // 这里不再重复判 current.denies(...)，避免同一名单在装配/引擎/适配器三处各写一遍。
        // 审批口径只有一处来源：本轮生效的权限档位（会话栏 > 智能体 > 平台默认）与工具的登记性质。
        // 这里不再按「污点」自行加一道 ASK：它会在「自动执行」档下凭空多出确认卡（线上一条普通命令
        // 就弹了卡），而外部内容带来的破坏性风险由 AgentxNativeToolGuard 兜（只对删除/覆盖/外发/越界写
        // 这类命令要人确认）。DSH 同样没有「读入外部内容 → 审批升级」这一层。
        PermissionMode mode = context == null ? null : context.getMode();
        // 「本次会话都允许」按工具名生效：这一把已被用户在本会话里放行就不再弹卡，其余工具照旧
        if (approvalRequired != null && approvalRequired.getAsBoolean() && mode != PermissionMode.DONT_ASK
                && (sessionApproved == null || !sessionApproved.getAsBoolean())) {
            if (!approvalCanAsk) {
                return Mono.just(PermissionDecision.deny("该工具需要执行前确认，而本轮回合没有可应答的在场通道："
                        + getName() + "（请改用无需确认的能力完成）"));
            }
            return Mono.just(PermissionDecision.ask("执行 " + getName() + " 需要你在场确认"));
        }
        return Mono.just(PermissionDecision.allow("允许"));
    }

    @Override
    public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
        return Mono.fromCallable(() -> {
                    Map<String, Object> input = param.getInput() == null
                            ? Collections.emptyMap() : param.getInput();
                    // 每次调用现搭一份上下文：这把工具在同一轮里可能被并发调多次，
                    // 共用一个 Map 就是甲次调用读到乙次的框架状态
                    Map<String, Object> context = new HashMap<>(contextSupplier.get());
                    AgentState state = RuntimeContext.resolveAgentState(
                            param.getRuntimeContext(), param.getAgent());
                    if (state != null){ context.put(CTX_AGENT_STATE, state); }
                    String result = callback.call(JSON.toJSONString(input), new ToolContext(context));
                    if (!untrustedResult){ return ToolResultBlock.text(result); }
                    markTainted();
                    return ToolResultBlock.text(UntrustedContent.toolResult("工具 " + getName(),
                            result == null ? "" : result));
                })
                // 工具是真阻塞调用（检索/HTTP/沙盒等待），必须离开框架的响应式线程
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorResume(e -> e instanceof io.agentscope.core.tool.ToolSuspendException
                        // 挂起是框架的「等人回答」信号，必须原样交回框架去记待办；
                        // 在这里吞掉就变成一条普通工具失败，待办与接续执行都不会发生
                        ? Mono.error(e) : Mono.just(errorResult(e)));
    }

    /** 失败文本同样是远端返回的数据，可能夹带指令：同样标脏并套信封，不让错误通道成为旁路。 */
    private ToolResultBlock errorResult(Throwable e) {
        String message = rootMessage(e);
        if (!untrustedResult){ return ToolResultBlock.error(message); }
        markTainted();
        return ToolResultBlock.error(UntrustedContent.toolResult("工具 " + getName() + "（失败）", message));
    }

    private void markTainted() {
        AgentxTaint t = taint == null ? null : taint.get();
        if (t != null){ t.mark(getName()); }
    }

    private boolean isTainted() {
        AgentxTaint t = taint == null ? null : taint.get();
        return t != null && t.tainted();
    }

    private static String rootMessage(Throwable e) {
        Throwable cur = e;
        while (cur.getCause() != null && cur.getCause() != cur){ cur = cur.getCause(); }
        return cur.getMessage() == null ? cur.getClass().getSimpleName() : cur.getMessage();
    }

    private static String truncate(String s) {
        return s != null && s.length() > 120 ? s.substring(0, 120) + "…" : s;
    }
}
