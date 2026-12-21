package com.wenqu.ai.service.workflow;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;
import com.alibaba.cloud.ai.graph.CompileConfig;
import com.alibaba.cloud.ai.graph.CompiledGraph;
import com.alibaba.cloud.ai.graph.KeyStrategyFactory;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.StateGraph;
import com.alibaba.cloud.ai.graph.action.AsyncNodeAction;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.SessionMapper;
import com.wenqu.ai.mapper.ToolApprovalMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.ToolApproval;
import com.wenqu.ai.sandbox.ProvisionerSandboxBackend;
import com.wenqu.ai.service.agents.AgentService;
import com.wenqu.ai.service.auth.CredentialService;
import com.wenqu.ai.service.chat.ChatService;
import com.wenqu.ai.service.chat.CollectingSseEmitter;
import com.wenqu.ai.service.chat.TurnSource;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.document.DocumentService;
import com.wenqu.ai.service.knowledge.KbRetrievalParamService;
import com.wenqu.ai.service.mcp.McpClientService;
import com.wenqu.ai.service.model.ModelRegistryService;
import com.wenqu.ai.service.retrieval.HybridRetrievalService;
import com.wenqu.ai.service.retrieval.RerankService;
import com.wenqu.ai.service.sandbox.SandboxService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.skill.WenquSkillRepository;
import lombok.extern.slf4j.Slf4j;
import com.wenqu.ai.service.retrieval.HybridRetrievalService.Hit;

/**
 * 工作流执行引擎：DSL → StateGraph 的<b>唯一翻译层</b>（上游 API 变动只改这里）。
 * <p>
 * <b>节点要点</b>：
 * <ul>
 *   <li>approval 采用<b>挂起-快照-短路重放</b>方案：节点落 PENDING 审批记录后抛
 *       {@link WorkflowSuspendException}，run 落 waiting_approval + 状态快照；
 *       审批接口按快照恢复（已完成节点短路回放，仅挂起节点及其下游真正执行），
 *       不依赖框架 checkpoint；</li>
 *   <li>loop 节点打破 DAG 限制：校验器只放行<b>源自 loop 节点</b>的回跳边，
 *       运行期 loopCount 计数 + maxSteps 双闸。</li>
 * </ul>
 * <p>
 * 结构决策（继承 SubAgentOrchestrator 的已验证结论）：图按次编译、动作闭包
 * {@link WorkflowRunCtx}；节点内身份/配置一律经 {@link #withReplay} 显式重放；
 * 输出键按 {@code wf:<nodeId>.<key>} 命名进 state；条件类节点（condition/approval/loop）
 * 在节点体内裁决路由、出边动作只读映射。
 *
 * @author yuanke
 */
@Slf4j
@Service
public class WorkflowEngine {

    /** 变量引用语法：{{nodeId.key}}（与校验器/表达式求值器同一口径） */
    public static final java.util.regex.Pattern VAR_REF =
            java.util.regex.Pattern.compile("\\{\\{\\s*([A-Za-z0-9_-]+)\\.([A-Za-z0-9_]+)\\s*\\}\\}");

    /**
     * 代码节点的上游数据注入路径：引擎进沙盒执行代码前，把<b>开始节点入参</b>（裸键，如 {@code question}）
     * 与<b>各节点输出</b>（{@code wf:<id>.<key>}）序列化成 JSON 写到该路径，代码自行读取——code 节点不做
     * {{}} 渲染，这是动态数据进入代码的唯一通道（契约固定：/tmp/wf_inputs.json）。
     */
    static final String CODE_INPUTS_PATH = "/tmp/wf_inputs.json";

    /** 上游数据注入的序列化器（state 值均为节点输出：字符串/数字/List&lt;Map&gt;，JSON 友好） */
    private static final com.fasterxml.jackson.databind.ObjectMapper CODE_INPUTS_MAPPER =
            new com.fasterxml.jackson.databind.ObjectMapper();

    private final WorkflowValidator validator;
    private final ChatClient chatClient;
    private final HybridRetrievalService retrievalService;
    private final ConfigService configService;
    private final ModelRegistryService modelRegistryService;
    private final UserMapper userMapper;
    private final SandboxService sandboxService;
    private final AgentService agentService;
    private final ChatService chatService;
    private final SessionService sessionService;
    /** 工作区归属透传：运行期临时会话打上工作区（见 runGraph 的 ctx.projectId） */
    private final SessionMapper sessionMapper;
    private final ToolApprovalMapper toolApprovalMapper;
    private final RerankService rerankService;
    /** 技能读取：走框架技能仓库，按当前 uid 解析可见技能。 */
    private final WenquSkillRepository skillRepository;
    private final McpClientService mcpClientService;
    private final CredentialService credentialService;
    /** 库级检索参数：重排模型按节点选中的库收敛（与问答工具同一口径） */
    private final KbRetrievalParamService kbRetrievalParams;
    /** 知识写入节点：文本入库（复用上传解析管线） */
    private final DocumentService documentService;
    /** 知识写入防环登记：本 run 写入的文档被 kb.docIndexed 订阅命中时按链深熔断 */
    private final WorkflowEventChainRegistry eventChainRegistry;

    public WorkflowEngine(WorkflowValidator validator, ChatClient chatClient,
                          HybridRetrievalService retrievalService, ConfigService configService,
                          ModelRegistryService modelRegistryService,
                          com.wenqu.ai.mapper.UserMapper userMapper,
                          SandboxService sandboxService, AgentService agentService,
                          ChatService chatService, SessionService sessionService,
                          com.wenqu.ai.mapper.ToolApprovalMapper toolApprovalMapper,
                          RerankService rerankService,
                          com.wenqu.ai.skill.WenquSkillRepository skillRepository,
                          McpClientService mcpClientService, CredentialService credentialService,
                          com.wenqu.ai.mapper.SessionMapper sessionMapper,
                          KbRetrievalParamService kbRetrievalParams,
                          DocumentService documentService,
                          WorkflowEventChainRegistry eventChainRegistry) {
        this.validator = validator;
        this.chatClient = chatClient;
        this.retrievalService = retrievalService;
        this.configService = configService;
        this.modelRegistryService = modelRegistryService;
        this.userMapper = userMapper;
        this.sandboxService = sandboxService;
        this.agentService = agentService;
        this.chatService = chatService;
        this.sessionService = sessionService;
        this.sessionMapper = sessionMapper;
        this.toolApprovalMapper = toolApprovalMapper;
        this.rerankService = rerankService;
        this.skillRepository = skillRepository;
        this.mcpClientService = mcpClientService;
        this.credentialService = credentialService;
        this.kbRetrievalParams = kbRetrievalParams;
        this.documentService = documentService;
        this.eventChainRegistry = eventChainRegistry;
    }

    /**
     * 当前可编译执行的节点类型（start/end 虚实各半见 buildGraph）。
     */
    public static final List<String> EXECUTABLE = List.of(
            "start", "end", "llm", "retrieval", "condition",
            "http", "code", "subagent", "approval", "loop", "template",
            "skill", "mcp", "kb_write");

    /** 条件类（路由器）节点：出边携带分支键、节点体内裁决路由（condition/approval/loop 同范式） */
    public static final Set<String> ROUTER_TYPES = Set.of("condition", "approval", "loop");

    /** 节点输出在 state 中的键前缀：wf:&lt;nodeId&gt;.&lt;key&gt;（nodeId 不含 "."，键注入安全） */
    static String nsKey(String nodeId, String key) {
        return "wf:" + nodeId + "." + key;
    }

    /** 编译 dry-run（校验接口用）：结构与类型门通过即图可编译，不执行 */
    public CompiledGraph compile(WorkflowDsl dsl) {
        return buildGraph(dsl, null, 100);
    }

    /** 执行编译：节点动作闭包 ctx（trace 收集/身份重放/模型引用/恢复快照），recursionLimit 用本轮 maxSteps */
    public CompiledGraph compile(WorkflowDsl dsl, WorkflowRunCtx ctx) {
        return buildGraph(dsl, ctx, Math.max(1, ctx.maxSteps));
    }

    private CompiledGraph buildGraph(WorkflowDsl dsl, WorkflowRunCtx ctx, int maxSteps) {
        List<String> errors = validator.validate(dsl);
        if (!errors.isEmpty()) {
            throw new BizException("工作流校验未通过：" + String.join("；", errors));
        }
        for (WorkflowDsl.Node n : dsl.getNodes()) {
            if (!EXECUTABLE.contains(n.getType())) {
                throw new BizException("节点「" + n.getId() + "」的类型 " + n.getType() + " 未注册");
            }
        }
        try {
            // 未注册键默认 REPLACE（OverAllState.updateState 源码口径）——节点输出键 wf:* 动态生长，无需预登记
            KeyStrategyFactory ksf = () -> new HashMap<>();
            StateGraph graph = new StateGraph("workflow", ksf);

            // ---- 真实节点（end 也是真实节点：渲染 outputs 进 state）----
            Map<String, WorkflowDsl.Node> byId = new LinkedHashMap<>();
            for (WorkflowDsl.Node n : dsl.getNodes()){ byId.put(n.getId(), n); }
            for (WorkflowDsl.Node n : dsl.getNodes()) {
                if ("start".equals(n.getType())){ continue; }// 虚拟：出边改从 START 出发// 虚拟：出边改从 START 出发
                graph.addNode(n.getId(), wrap(n, ctx, bodyOf(n, ctx)));
            }

            // ---- 边翻译：start 虚拟（出边从 START 出发）；end 是真实节点，end→END 终止边统一补 ----
            for (WorkflowDsl.Node n : dsl.getNodes()) {
                if (!"end".equals(n.getType())){ continue; }
                graph.addEdge(n.getId(), StateGraph.END);
            }
            Set<String> translated = new LinkedHashSet<>();
            Map<String, Map<String, String>> condMappings = new LinkedHashMap<>();   // 路由节点 → branch→target
            for (WorkflowDsl.Edge e : dsl.getEdges()) {
                String from = "start".equals(byId.get(e.getFrom()).getType()) ? StateGraph.START : e.getFrom();
                if (ROUTER_TYPES.contains(byId.get(e.getFrom()).getType())) {
                    // 路由出边：不 addEdge，攒 mappings 后统一 addConditionalEdges（同一节点两种出边会被库拒）
                    condMappings.computeIfAbsent(e.getFrom(), k -> new LinkedHashMap<>()).put(e.getBranch(), e.getTo());
                    continue;
                }
                if (!translated.add(from + ">" + e.getTo())) {
                    throw new BizException("节点「" + e.getFrom() + "」有多条无条件出边指向「" + e.getTo()
                            + "」：重复连线（多个后继请改用条件分支区分路径）");
                }
                graph.addEdge(from, e.getTo());
            }
            for (Map.Entry<String, Map<String, String>> en : condMappings.entrySet()) {
                graph.addConditionalEdges(en.getKey(),
                        com.alibaba.cloud.ai.graph.action.AsyncEdgeAction.edge_async(state -> {
                            Object route = state.value(nsKey(en.getKey(), "route")).orElse(null);
                            if (route == null) {
                                throw new BizException("路由节点「" + en.getKey() + "」未产出路由键（节点体未执行或未命中任何分支）");
                            }
                            return String.valueOf(route);
                        }),
                        en.getValue());
            }
            CompiledGraph compiled = graph.compile(CompileConfig.builder().recursionLimit(maxSteps).build());
            log.info("[WORKFLOW] DSL 编译通过：{} 节点 / {} 边（maxSteps={}）", dsl.getNodes()
                .size(), dsl.getEdges().size(), maxSteps);
            return compiled;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException("图编译失败：" + e.getMessage());
        }
    }

    // --------------------------------------------------------------------------------------------------
    // 节点执行体
    // --------------------------------------------------------------------------------------------------

    /** 节点体执行结果：output 进 state（裸键，包装层再加节点前缀）；traceOutput 只进 trace 不进 state */
    record NodeOut(Map<String, Object> output, Integer promptTokens, Integer completionTokens,
                           Object traceOutput) {
        public static NodeOut of(Map<String, Object> output) {
            return new NodeOut(output, null, null, output);
        }
    }

    /**
     * 节点包装层：恢复短路 + 计时 + trace + 失败重试 + 输出键加节点前缀进 state。
     * <ul>
     *   <li><b>恢复短路</b>：resumeOutputs 含该节点（上次运行的快照）→ 直接回放输出，不执行节点体——
     *       人工审核恢复与失败检查点续跑时已完成节点零成本续跑；</li>
     *   <li><b>失败重试</b>：config.retries（0~3，默认 0）声明瞬时失败（LLM 网关抖动/HTTP 超时等）
     *       的自动重试次数——每次失败记一条 retrying trace（含第几次与原因），重试成功记 success trace；
     *       {@link WorkflowSuspendException}（人工审核挂起）不是失败，不重试；</li>
     *   <li>重试耗尽 fail-loud：记 failed trace 后上抛，让整轮 run 落 failed（带检查点快照）。</li>
     * </ul>
     */
    private AsyncNodeAction wrap(WorkflowDsl.Node n, WorkflowRunCtx ctx, Function<OverAllState, NodeOut> body) {
        return AsyncNodeAction.node_async(state -> {
            if (ctx != null && ctx.resumeOutputs.containsKey(n.getId())) {
                return namespace(n.getId(), ctx.resumeOutputs.get(n.getId()));
            }
            long t0 = System.currentTimeMillis();
            // 并发可视化：节点开始事件（重试不重复回调；挂起/短路重放的节点不回调——它们不是"开始"）
            if (ctx != null){ ctx.nodeStart(n.getId(), n.getType()); }
            Map<String, Object> inputSnapshot = ctx == null ? Map.of() : inputSnapshot(n, ctx, state);
            int attempts = WorkflowNodeConfig.cfgInt(n, "retries", 0, 0, 3) + 1;
            Exception last = null;
            final long startMs = ctx == null ? 0 : t0 - ctx.t0;   // 执行起点偏移：历史页并行段重建用
            for (int attempt = 1; attempt <= attempts; attempt++) {
                try {
                    NodeOut out = body.apply(state);
                    long ms = System.currentTimeMillis() - t0;
                    if (ctx != null) {
                        ctx.trace(n.getId(), n.getType(), "success", inputSnapshot, out.traceOutput(), ms, startMs,
                                out.promptTokens(), out.completionTokens(),
                                attempt > 1 ? "第 " + attempt + " 次尝试成功（前 " + (attempt - 1) + " 次失败已重试）" : null);
                        ctx.fullOutputs.put(n.getId(), out.output());
                    }
                    return namespace(n.getId(), out.output());
                } catch (WorkflowSuspendException e) {
                    if (ctx != null) {
                        ctx.trace(n.getId(), n.getType(), "waiting", inputSnapshot, e.traceOutput,
                                System.currentTimeMillis() - t0, startMs, null, null, null);
                    }
                    throw e;
                } catch (Exception e) {
                    last = e;
                    // 还有重试余量 → 记 retrying trace 进入下一轮；耗尽 → 落 failed trace 上抛
                    if (attempt < attempts) {
                        if (ctx != null) {
                            ctx.trace(n.getId(), n.getType(), "retrying", inputSnapshot, null,
                                    System.currentTimeMillis() - t0, startMs, null, null,
                                    "第 " + attempt + " 次失败，重试中（共 " + (attempts - 1) + " 次重试）："
                                            + WorkflowRunCtx.abbreviate(e.getMessage() == null
                                                    ? e.getClass().getSimpleName() : e.getMessage(), 300));
                        }
                        continue;
                    }
                }
            }
            long ms = System.currentTimeMillis() - t0;
            if (ctx != null) {
                ctx.trace(n.getId(), n.getType(), "failed", inputSnapshot, null, ms, startMs, null, null,
                        attempts > 1 && last != null
                                ? "重试 " + (attempts - 1) + " 次后仍失败：" + WorkflowRunCtx.abbreviate(
                                        last.getMessage() == null
                                                ? last.getClass().getSimpleName() : last.getMessage(), 300)
                                : (last == null ? null : last.getMessage()));
            }
            throw last instanceof RuntimeException re ? re : new IllegalStateException(last);
        });
    }

    private static Map<String, Object> namespace(String nodeId, Map<String, Object> out) {
        Map<String, Object> namespaced = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : out.entrySet()) {
            if (e.getValue() != null){ namespaced.put(nsKey(nodeId, e.getKey()), e.getValue()); }
        }
        return namespaced;
    }

    /** 按类型分派节点体（start 永不进入：虚拟节点不 addNode） */
    private Function<OverAllState, NodeOut> bodyOf(WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return switch (n.getType()) {
            case "llm" -> llmBody(n, ctx);
            case "retrieval" -> retrievalBody(n, ctx);
            case "condition" -> routerBody(n, ctx, false);
            case "http" -> httpBody(n, ctx);
            case "code" -> codeBody(n, ctx);
            case "subagent" -> subagentBody(n, ctx);
            case "approval" -> approvalBody(n, ctx);
            case "loop" -> routerBody(n, ctx, true);
            case "template" -> templateBody(n, ctx);
            case "skill" -> skillBody(n, ctx);
            case "mcp" -> mcpBody(n, ctx);
            case "kb_write" -> kbWriteBody(n, ctx);
            case "end" -> endBody(n, ctx);
            default -> throw new BizException("节点「" + n.getId() + "」类型 " + n.getType() + " 无执行体");
        };
    }

    /** 配置里声明的输入键（cfg.key）取值；未填且必填 → fail-loud（错误信息带节点 id） */

    /** 整数配置（缺省默认值 + 范围钳制） */

    /** 布尔配置：true/1 均视为开（画布开关落 boolean，手写 DSL 可能给 "1"/"true"） */

    /** LLM 节点（语义与超时/流式口径见 {@link WorkflowLlmNode}）。 */
    private Function<OverAllState, NodeOut> llmBody(WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return llmNode.body(llmHost, n, ctx);
    }

    private final WorkflowLlmNode llmNode = new WorkflowLlmNode();

    private final WorkflowLlmNode.Host llmHost = new WorkflowLlmNode.Host() {
        @Override
        public ChatClient chatClient() {
            return WorkflowEngine.this.chatClient;
        }

        @Override
        public Object resolveRef(String ref, WorkflowRunCtx ctx, OverAllState state) {
            return WorkflowEngine.resolveRef(ref, ctx, state);
        }
    };

    /** 知识库检索节点（语义见 {@link WorkflowRetrievalNode}）。 */
    private Function<OverAllState, NodeOut> retrievalBody(WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return retrievalNode.body(retrievalHost, n, ctx);
    }

    private final WorkflowRetrievalNode retrievalNode = new WorkflowRetrievalNode();

    private final WorkflowRetrievalNode.Host retrievalHost = new WorkflowRetrievalNode.Host() {
        @Override
        public HybridRetrievalService retrieval() {
            return retrievalService;
        }

        @Override
        public RerankService rerank() {
            return rerankService;
        }

        @Override
        public KbRetrievalParamService kbParams() {
            return kbRetrievalParams;
        }

        @Override
        public <T> T withReplay(WorkflowRunCtx ctx, java.util.function.Supplier<T> body) {
            return WorkflowEngine.this.withReplay(ctx, body);
        }

        @Override
        public Object resolveRef(String ref, WorkflowRunCtx ctx, OverAllState state) {
            return WorkflowEngine.resolveRef(ref, ctx, state);
        }
    };

    /** 节点显式声明的低分阈值（config.minScore）；未声明返回 null = 跟随命中库的库级门 */
    private Double declaredMinScore(WorkflowDsl.Node n) {
        return WorkflowRetrievalNode.declaredMinScore(n);
    }

    /** 低分门：排序分（重排分??融合分，与主链路同口径）低于阈值的块剔除；阈值 ≤0 原样返回（公开纯函数，供用例直接验证） */
    public static List<Hit> filterByMinScore(List<Hit> hits, double minScore) {
        return filterByMinScore(hits, minScore, minScore, false);
    }

    /**
     * 低分门（分域双门 + 单侧约束，与主链路上下文填充同款语义）：
     * 重排分走 rerankGate；未重排（重排关闭/失败回退）的融合分走 fusionGate——两个分值域分布不同，
     * 一个绝对门不可能同时对两者成立；重排已实际执行时，未重排候选（超出重排区间的尾部）不得借融合门入场。
     * 两侧阈值都 ≤0 且重排未执行时原样返回（公开纯函数，供用例直接验证）。
     */
    public static List<Hit> filterByMinScore(List<Hit> hits, double rerankGate, double fusionGate,
        boolean rerankActive) {
        if (hits == null || hits.isEmpty()){ return hits; }
        if (rerankGate <= 0 && fusionGate <= 0 && !rerankActive){ return hits; }
        List<Hit> out = new ArrayList<>(hits.size());
        for (Hit h : hits) {
            if (rerankActive && h.rerankScore() == null){ continue; }
            double rankScore = h.rerankScore() != null ? h.rerankScore() : h.score();
            double gate = h.rerankScore() != null ? rerankGate : fusionGate;
            if (gate <= 0 || rankScore >= gate){ out.add(h); }
        }
        return out;
    }

    /** config.kbIds：JSON 数组 → Collection；空/null → null（全局检索） */

    // ----条件路由（condition 原语义 + loop 计数闸共用一个节点体）----

    /**
     * 路由节点体：按 config.branches 声明序求值，首个命中的分支键写进 state（wf:&lt;id&gt;.route），
     * 由出边动作映射目标。key=else 的分支视为兜底。全落空且无 else → fail-loud。
     * <p>loop 节点在同一体上叠加<b>迭代计数</b>：每次执行 loopCount+1（持久在 state，跨迭代累加），
     * 超过 config.maxLoops 即 fail-loud（编译期校验 maxLoops 声明 + 运行期计数 = 双闸；
     * 另有 recursionLimit 硬兜底）。
     */
    private Function<OverAllState, NodeOut> routerBody(WorkflowDsl.Node n, WorkflowRunCtx ctx, boolean isLoop) {
        return state -> {
            Integer loopCount = null;
            Map<String, Object> output = new LinkedHashMap<>();
            if (isLoop) {
                int maxLoops = WorkflowNodeConfig.cfgInt(n, "maxLoops", 5, 1, 100);
                int count = 1;
                try {
                    Object prev = state.value(nsKey(n.getId(), "loopCount")).orElse(null);
                    if (prev instanceof Number num){ count = num.intValue() + 1; }
                } catch (Exception ignored) {
                }
                if (count > maxLoops) {
                    throw new BizException("循环节点「" + n.getId() + "」已达最大迭代次数 " + maxLoops
                            + "（当前第 " + count + " 轮）——请检查回跳条件是否永远为真");
                }
                loopCount = count;
                output.put("loopCount", count);
            }
            List<Map<String, Object>> branches = branchesOf(n);
            Map<String, Object> refs = new LinkedHashMap<>();
            for (Map<String, Object> b : branches) {
                String key = String.valueOf(b.get("key"));
                String expr = b.get("expr") == null ? "" : String.valueOf(b.get("expr")).trim();
                if ("else".equals(key)) {
                    output.put("route", key);
                    return routeOut(n, output, key, "兜底分支");
                }
                for (String ref : refsOf(b.get("expr"))){ refs.put(ref, resolveRef(ref, ctx, state)); }
                boolean hit;
                try {
                    hit = WorkflowExpr.eval(expr, refs);
                } catch (BizException e) {
                    throw new BizException((isLoop ? "循环节点" : "条件节点")
                        + "「" + n.getId() + "」分支「" + key + "」：" + e.getMessage());
                }
                if (hit) {
                    output.put("route", key);
                    return routeOut(n, output, key, expr);
                }
            }
            throw new BizException((isLoop ? "循环节点" : "条件节点") + "「" + n.getId() + "」所有分支均未命中且未声明 else 兜底分支");
        };
    }

    private static NodeOut routeOut(WorkflowDsl.Node n, Map<String, Object> output, String key, String matchedExpr) {
        Map<String, Object> trace = new LinkedHashMap<>(output);   // loop 时带 loopCount
        trace.put("branch", key);
        trace.put("matched", WorkflowRunCtx.abbreviate(matchedExpr, 200));
        return new NodeOut(output, null, null, trace);
    }

    /** config.branches：[{key, expr}, ...]（结构校验已保证声明与出边对账，这里只做形状兜底） */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> branchesOf(WorkflowDsl.Node n) {
        Object v = n.getConfig() == null ? null : n.getConfig().get("branches");
        List<Map<String, Object>> out = new ArrayList<>();
        if (v instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m){ out.add((Map<String, Object>) m); }
            }
        }
        return out;
    }

    // ----http ----

    /** http 节点（含 SPA 渲染抓取与凭据脱敏，语义见 {@link WorkflowHttpNode}）。 */
    private Function<OverAllState, NodeOut> httpBody(WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return httpNode.body(httpHost, n, ctx);
    }

    private final WorkflowHttpNode httpNode = new WorkflowHttpNode();

    private final WorkflowHttpNode.Host httpHost = new WorkflowHttpNode.Host() {
        @Override
        public boolean sandboxEnabled() {
            return configService.getBoolean("tool.sandbox.enabled");
        }

        @Override
        public ProvisionerSandboxBackend backend(String scope, String uid) {
            return sandboxService.backend(scope, uid);
        }

        @Override
        public <T> T withReplay(WorkflowRunCtx ctx, java.util.function.Supplier<T> body) {
            return WorkflowEngine.this.withReplay(ctx, body);
        }

        @Override
        public Object resolveRef(String ref, WorkflowRunCtx ctx, OverAllState state) {
            return WorkflowEngine.resolveRef(ref, ctx, state);
        }

        @Override
        public Map<String, String> credentialPlain(String uid) {
            return credentialService.plainByName(uid);
        }

        @Override
        public NodeOut nodeOut(Map<String, Object> output, Object trace) {
            return new NodeOut(output, null, null, trace);
        }
    };

    // ----code ----

    /**
     * 代码执行节点：Python/Node，走 Docker 沙盒（scope=workflow+uid，跨运行复用同一容器）。
     * 代码<b>原样执行</b>不做变量渲染（{{}} 在代码里语义不可控）；需要上游动态数据时，引擎在进沙盒前
     * 把上游节点输出（state 里全部 {@code wf:<id>.<key>}）写成 JSON 到 {@link #CODE_INPUTS_PATH}
     * （/tmp/wf_inputs.json），代码读取该文件取值——这是动态数据进入代码的唯一通道。
     * 超时与输出截断沿用沙盒 provisioner 口径（commandTimeoutSeconds/maxOutputBytes）。
     */
    private Function<OverAllState, NodeOut> codeBody(WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return state -> {
            if (!configService.getBoolean("tool.sandbox.enabled")) {
                throw new BizException("节点「" + n.getId() + "」代码执行依赖沙盒，请先在设置页开启「沙盒 API 与工作流节点」（tool.sandbox.enabled）");
            }
            String lang = WorkflowNodeConfig.cfgStr(n, "language", true).toLowerCase(Locale.ROOT);
            if (!List.of("python", "node").contains(lang)) {
                throw new BizException("节点「" + n.getId() + "」仅支持 python / node（当前 " + lang + "）");
            }
            String code = WorkflowNodeConfig.cfgStr(n, "code", true);
            int timeoutSeconds = WorkflowNodeConfig.cfgInt(n, "timeoutSeconds", 60, 1, 300);
            String file = "/tmp/wf_" + n.getId() + "_" + System.currentTimeMillis() + ("python"
                .equals(lang) ? ".py" : ".js");
            String cmd = ("python".equals(lang) ? "python3 " : "node ") + file;
            // 上游数据注入：开始节点入参（裸键，如 question）+ 各节点输出（wf:<id>.<key>）序列化成 JSON，
            // 代码读 CODE_INPUTS_PATH；键口径与 {{}} 解析一致（start 取 ctx.inputs，其余取 state）。
            Map<String, Object> upstream = new LinkedHashMap<>();
            if (ctx != null && ctx.inputs != null){ upstream.putAll(ctx.inputs); }
            for (Map.Entry<String, Object> e : state.data().entrySet()) {
                if (e.getKey() != null && e.getKey().startsWith("wf:")){ upstream.put(e.getKey(), e.getValue()); }
            }
            String inputsJson;
            try {
                inputsJson = CODE_INPUTS_MAPPER.writeValueAsString(upstream);
            } catch (Exception ex) {
                throw new BizException("节点「" + n.getId() + "」上游数据序列化失败：" + ex.getMessage());
            }
            ProvisionerSandboxBackend.ExecuteResponse resp = withReplay(ctx, () -> {
                ProvisionerSandboxBackend backend = sandboxService.backend("workflow", ctx.uid);
                // putFile（覆盖语义、不受 user-data 可写根限制、失败抛异常）而非 write()：
                // write() 会把 /tmp 拒在客户端（可写根守卫），错误返回值若被忽略
                // 就变成执行期 python can't open file（exit=2）
                backend.putFile(file, code);
                backend.putFile(CODE_INPUTS_PATH, inputsJson);
                return backend.execute(cmd, timeoutSeconds);
            });
            String output = resp.output() == null ? "" : resp.output();
            if (resp.exitCode() == null || resp.exitCode() != 0) {
                throw new BizException("节点「" + n.getId() + "」代码执行失败（exit=" + resp.exitCode() + "）："
                        + WorkflowRunCtx.abbreviate(output, 500));
            }
            Map<String, Object> trace = new LinkedHashMap<>();
            trace.put("language", lang);
            trace.put("exitCode", resp.exitCode());
            trace.put("truncated", resp.truncated());
            trace.put("output", output);
            return new NodeOut(Map.of("output", output, "exitCode", resp.exitCode()), null, null, trace);
        };
    }

    // ----subagent ----

    /**
     * 子智能体节点：委派指定智能体作答——复用 ChatService.chat 全管线（智能体的知识库范围/
     * 工具/技能原样生效），身份按触发者装载（可见性按调用者），回答经 CollectingSseEmitter 收集。
     * 会话为<b>临时会话</b>：跑完即删（软删可审计），回答留在 trace 与 state，不污染会话列表。
     */
    private Function<OverAllState, NodeOut> subagentBody(WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return state -> {
            String agentId = WorkflowNodeConfig.cfgStr(n, "agentId", true);
            String prompt = render(WorkflowNodeConfig.cfgStr(n, "prompt", true), ref -> resolveRef(ref, ctx, state));
            String modelRef = WorkflowNodeConfig.cfgStr(n, "modelRef", false);   // 空 → 走触发者个人默认（管线内解析）
            Agent agent = withReplay(ctx, () -> agentService.resolveForTurn(agentId, null));
            if (agent == null) {
                throw new BizException("节点「" + n.getId() + "」智能体不存在或对当前用户不可见");
            }
            int timeoutMs = withReplay(ctx,
                    () -> Math.max(30_000, configService.getInt("workflow.subagentTimeoutMs", 3_600_000)));
            String sessionId = sessionService.createTempSession(ctx.uid);
            // 工作流挂工作区：运行期临时会话也归到该工作区（产物由 session 反推 project，跑完删会话不影响产物归属）
            if (ctx.projectId != null && !ctx.projectId.isBlank()) {
                sessionMapper.update(null,
                        new LambdaUpdateWrapper<com.wenqu.ai.model.Session>()
                                .eq(com.wenqu.ai.model.Session::getId, sessionId)
                                .set(com.wenqu.ai.model.Session::getProjectId, ctx.projectId));
            }
            CollectingSseEmitter sink = new CollectingSseEmitter();
            try {
                withReplay(ctx, () -> {
                    chatService.chat(ChatCommand.builder()
                            .sessionId(sessionId).question(prompt).userId(ctx.uid)
                            .userImages(List.of()).attachments(List.of()).skills(List.of())
                            .agentId(agentId).modelOverride(modelRef)
                            // 防环链深：本次运行所处的嵌套层交给子轮——它再调工作流工具或被分派到
                            // 绑定工作流时，运行入口据此拒绝超深嵌套（见 WorkflowService.runForAgent）
                            .wfDepth(ctx.wfDepth)
                            // 标明这轮由工作流子智能体发起：通知过滤与账本据此区分来处
                            .source(TurnSource.WORKFLOW).sourceName(agent.getName())
                            .build(), sink);
                    return null;
                });
                if (!sink.awaitDone(timeoutMs)) {
                    throw new BizException("节点「" + n.getId() + "」子智能体回答超时（" + timeoutMs / 1000 + " 秒）");
                }
                if (sink.lastError() != null && !sink.lastError().isBlank()) {
                    throw new BizException("节点「" + n.getId() + "」子智能体执行失败：" + sink.lastError());
                }
                String answer = sink.answer() == null ? "" : sink.answer();
                if (answer.isBlank()) {
                    throw new BizException("节点「" + n.getId() + "」子智能体未产生回答");
                }
                Map<String, Object> trace = new LinkedHashMap<>();
                trace.put("agentId", agentId);
                trace.put("agentName", agent.getName());
                trace.put("answer", answer);
                return new NodeOut(Map.of("answer", answer), null, null, trace);
            } finally {
                // 收集型通道不触发 onCompletion，必须主动清登记；临时会话随手删（软删，审计留痕）
                ChatRunRuntime.forgetSseChannel(sink);
                try {
                    sessionService.deleteSession(ctx.uid, sessionId);
                } catch (Exception ignored) {
                }
            }
        };
    }

    // ----approval ----

    /**
     * 人工审核节点（挂起-快照-短路重放）：
     * <ul>
     *   <li>无裁决 → 渲染审批提示、落 PENDING 审批记录（复用 c_ai_tool_approval：
     *       sessionId 存 runId、toolName 存 workflow:节点id），抛 {@link WorkflowSuspendException}
     *       让整轮 run 挂起为 waiting_approval + 状态快照；</li>
     *   <li>有裁决（恢复执行，ctx.approvalDecisions）→ 路由 approve / reject 分支；
     *       分支声明与连线由校验器强制（approve/reject 必须都有）。</li>
     * </ul>
     */
    private Function<OverAllState, NodeOut> approvalBody(WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return state -> {
            Boolean decision = ctx.approvalDecisions.get(n.getId());
            if (decision != null) {
                String route = decision ? "approve" : "reject";
                Map<String, Object> output = new LinkedHashMap<>();
                output.put("route", route);
                Map<String, Object> trace = new LinkedHashMap<>();
                trace.put("branch", route);
                trace.put("decision", decision ? "approved" : "rejected");
                return new NodeOut(output, null, null, trace);
            }
            String prompt = render(WorkflowNodeConfig.cfgStr(n, "prompt", true), ref -> resolveRef(ref, ctx, state));
            int timeoutSeconds = WorkflowNodeConfig.cfgInt(n, "timeoutSeconds", 120, 30, 86_400);
            ToolApproval rec = new ToolApproval();
            rec.setId(java.util.UUID.randomUUID().toString());
            rec.setSessionId(ctx.runId);                 // 审批记录的 sessionId 语义 = 工作流运行 id
            rec.setUserId(ctx.uid);                      // 仅运行发起人可裁决
            rec.setToolName("workflow:" + n.getId());
            rec.setStatus("PENDING");
            rec.setRequestArgs(com.alibaba.fastjson2.JSON.toJSONString(
                    Map.of("prompt", prompt, "timeoutSeconds", timeoutSeconds)));
            rec.setCreatedAt(java.time.LocalDateTime.now());
            toolApprovalMapper.insert(rec);
            Map<String, Object> traceOut = new LinkedHashMap<>();
            traceOut.put("prompt", prompt);
            traceOut.put("approvalId", rec.getId());
            traceOut.put("timeoutSeconds", timeoutSeconds);
            throw new WorkflowSuspendException(rec.getId(), n.getId(), traceOut);
        };
    }

    // ----template ----

    /** 模板/变量聚合节点：多路输出拼 prompt——纯文本渲染，输出 {text}（多视角并行的汇总场景） */
    private Function<OverAllState, NodeOut> templateBody(WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return state -> {
            String text = render(WorkflowNodeConfig.cfgStr(n, "template", true), ref -> resolveRef(ref, ctx, state));
            return NodeOut.of(Map.of("text", text));
        };
    }

    // ---- kb_write（知识写入，与 retrieval 成读→加工→写回闭环） ----

    /**
     * 知识写入节点：把上游文本提交进知识库（走 {@link DocumentService#ingestText} 全套入库管线）。
     * 入库解析<b>异步</b>进行——节点语义是「提交」：docId 提交即定可被下游引用，run 收口不等待解析完成。
     * <p>
     * 权限在 ingestText 内 fail-loud（只有库创建者可写，自动化入口从严）；身份经 {@code withReplay}
     * 重放为运行发起人（ingestText 内部读 RequestUser 的口径与 upload 一致）。
     * <p>
     * 事件防环：本节点写入的文档登记进 {@link WorkflowEventChainRegistry}（链深 = 本 run 深度 + 1），
     * 文档解析完成事件再触发订阅工作流时按链深熔断——「写入→解析→再触发」的自环跑到上限自动停。
     */
    private Function<OverAllState, NodeOut> kbWriteBody(WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return state -> {
            String kbId = WorkflowNodeConfig.cfgStr(n, "kbId", true);
            String mode = WorkflowNodeConfig.cfgStr(n, "mode", false);
            boolean update = "update".equalsIgnoreCase(mode);
            String title = render(WorkflowNodeConfig.cfgStr(n, "title", !update), ref -> resolveRef(ref, ctx, state));
            String content = render(WorkflowNodeConfig.cfgStr(n, "content", true), ref -> resolveRef(ref, ctx, state));
            String docIdRef = render(WorkflowNodeConfig.cfgStr(n, "docId", false), ref -> resolveRef(ref, ctx, state));
            com.wenqu.ai.model.AiDocument doc = withReplay(ctx, () -> {
                try {
                    return documentService.ingestText(title, content, kbId, mode, docIdRef);
                } catch (BizException e) {
                    throw e;
                } catch (Exception e) {
                    throw new BizException("节点「" + n.getId() + "」知识写入失败：" + e.getMessage());
                }
            });
            // 链深登记：外部上传的文档无登记按 1 层起算（见 registry.chainDepth）
            eventChainRegistry.registerWrittenDoc(doc.getId(), chainDepthOf(ctx) + 1);
            Map<String, Object> trace = new LinkedHashMap<>();
            trace.put("kbId", kbId);
            trace.put("mode", update ? "update" : "create");
            if (update){ trace.put("docId", doc.getId()); }
            return new NodeOut(Map.of("docId", doc.getId(),
                            "fileName", doc.getFileName() == null ? "" : doc.getFileName(),
                            "status", "submitted"),
                    null, null, trace);
        };
    }

    /** 本 run 的链深（事件触发派发时注入 inputs._wfChainDepth；手动/API/定时/智能体触发 = 0） */
    static int chainDepthOf(WorkflowRunCtx ctx) {
        Object v = ctx == null || ctx.inputs == null ? null : ctx.inputs.get("_wfChainDepth");
        if (v instanceof Number num){ return Math.max(0, num.intValue()); }
        if (v instanceof String s && s.matches("\\d+")){ return Math.max(0, Integer.parseInt(s)); }
        return 0;
    }

    // ---- skill / mcp（生态节点） ----

    /**
     * 技能节点：把所选技能的<b>全文</b>注入下游上下文（与聊天「+」菜单里点名技能同一约定，
     * 见 {@code AgentscopeChatEngine.pickedSkillsText}）——输出 {@code text}，下游 llm 节点用
     * {@code {{skill_1.text}}} 引用即可让模型按技能要求作答。
     * <p>
     * 技能按归属人解析（内置技能 + 本人技能目录，同名以本人版为准）：名字取不到即 fail-loud，不静默降级。
     * 正文按平台常量 {@code ConfigDefaults.SKILL_MAX_FILE_CHARS} 截断（与聊天里点名技能同一口径），防止一篇长技能吃掉下游节点的预算。
     */
    private Function<OverAllState, NodeOut> skillBody(WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return state -> {
            List<String> names = cfgStrList(n, "skills");
            if (names.isEmpty()) {
                throw new BizException("节点「" + n.getId() + "」未选择任何技能");
            }
            StringBuilder sb = new StringBuilder();
            List<String> loaded = new ArrayList<>();
            int maxChars = com.wenqu.ai.config.ConfigDefaults.SKILL_MAX_FILE_CHARS;
            for (String refText : names) {
                com.wenqu.ai.skill.SkillRef parsed = com.wenqu.ai.skill.SkillRef.parse(refText);
                String name = parsed.filterName();
                String content = withReplay(ctx, () -> {
                    var entry = skillRepository.resolveRef(
                            io.agentscope.core.agent.RuntimeContext.builder()
                                .userId(ctx.uid).sessionId("workflow").build(),
                            "workflow", refText);
                    io.agentscope.core.skill.AgentSkill sk = entry == null ? null : entry.skill();
                    return sk == null ? null : sk.getSkillContent();
                });
                if (content == null || content.isBlank()) {
                    throw new BizException("节点「" + n.getId() + "」技能「" + name + "」不存在或当前用户不可用");
                }
                // 与聊天点名技能同一条截断口径：预算参数只有一处真源，两个入口不该各读各的
                if (content.length() > maxChars) {
                    content = content.substring(0, maxChars) + "\n…（正文超长已截断）";
                }
                loaded.add(parsed.canonicalText());
                sb.append("\n\n### 技能：").append(name).append("\n").append(content);
            }
            String text = "\n\n【工作流指定技能】请先完整阅读以下技能说明，再严格按技能要求处理后续任务：" + sb;
            Map<String, Object> trace = new LinkedHashMap<>();
            trace.put("skills", loaded);
            trace.put("chars", text.length());
            // 与 mcp 节点同一口径的旁路声明：这里直接读技能仓库，不经本轮工具回调，
            // 所以聊天守卫链（步数预算/工具卡/账本）都不适用——技能节点的留痕就是这条 trace。
            trace.put("guardBypass", "chat-guard-chain");
            return new NodeOut(Map.of("text", text, "skills", loaded), null, null, trace);
        };
    }

    /**
     * MCP 工具节点：调用某个 MCP server 的指定工具。参数模板（config.args）先做变量渲染，
     * 再序列化为 JSON 传给工具（Spring AI {@code ToolCallback.call}）。
     * <p>
     * 可见性：只取 {@code ctx.uid} 名下已启用的 server（{@code McpClientService.toolCallbacks(uid, {server})}
     * 内部按归属过滤），非本人/未启用的服务拿不到工具 → fail-loud，不静默降级。
     * 输出 {@code result}（工具返回文本）与 {@code server}/{@code tool} 便于下游与 trace 追溯。
     * <p>
     * <b>工具名按裸名匹配</b>：{@code SyncMcpToolCallback} 有两个名字——
     * {@code getToolDefinition().name()} 返回<b>带前缀</b>的 {@code prefixedToolName}，前缀由
     * {@code McpToolUtils.prefixedToolName(clientInfo.name, clientInfo.title, toolName)} 生成，
     * 吃的是<b>客户端自己声明的 info</b>（我们连接时填的），不是服务名；而 {@code getOriginalToolName()}
     * 才是 MCP server 报的裸名。用户在画布里按 /status 下拉选到的、库里 {@code c_ai_user_mcp} 记的、
     * 智能体工具清单展示的都是裸名，所以这里必须按裸名匹配——
     * 拿带前缀名比对会让每个真实工具都「找不到」，且错误文案把人引向「服务未启用」的错误方向。
     * 兜底：非 MCP 来源的 ToolCallback 没有 {@code getOriginalToolName}，退回按前缀名匹配。
     */
    private Function<OverAllState, NodeOut> mcpBody(WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return state -> {
            String server = WorkflowNodeConfig.cfgStr(n, "server", true);
            String tool = WorkflowNodeConfig.cfgStr(n, "tool", true);
            Map<String, Object> args = renderArgs(n, ctx, state);
            List<org.springframework.ai.tool.ToolCallback> callbacks =
                    withReplay(ctx, () -> mcpClientService.toolCallbacks(ctx.uid, Set.of(server)));
            org.springframework.ai.tool.ToolCallback target = callbacks.stream()
                    .filter(c -> tool.equals(originalToolName(c)))
                    .findFirst().orElse(null);
            if (target == null) {
                throw new BizException("节点「" + n.getId() + "」在 MCP 服务「" + server + "」下找不到工具「" + tool
                        + "」（服务未启用、连接失败、不属于当前用户，或该服务没有同名工具）");
            }
            String result;
            try {
                result = withReplay(ctx, () -> target.call(com.alibaba.fastjson2.JSON.toJSONString(args)));
            } catch (Exception e) {
                throw new BizException("节点「" + n.getId() + "」调用 MCP 工具「" + tool + "」失败："
                        + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            }
            if (result == null){ result = ""; }
            Map<String, Object> trace = new LinkedHashMap<>();
            trace.put("server", server);
            trace.put("tool", tool);
            trace.put("args", args);
            trace.put("result", result);
            // 显式声明本节点走的是聊天守卫链之外的直调路径。这里刻意**不**接 ChatService 那条守卫链：
            // ①画布的审批是独立的 approval 节点（挂起-快照-重放），把「按工具逐个问人」的聊天审批
            //    套上来会让每个 MCP 节点都等一张没人点的卡，等于打断在跑的画布；
            // ②留痕已由 node_traces 承担（args/result 全量入库），账本那张表是会话轮次维度的，
            //    与工作流 run 维度不同源。
            // 权限档位要作用到画布时，接入口在这里（而不是往 call 上再叠 if）。
            trace.put("guardBypass", "chat-guard-chain");
            return new NodeOut(Map.of("result", result, "server", server, "tool", tool), null, null, trace);
        };
    }

    /**
     * 回调的裸工具名（MCP server 报的名字）：{@code SyncMcpToolCallback.getOriginalToolName()}。
     * 非 MCP 来源的回调没有这个方法，退回 {@code getToolDefinition().name()}（此时无前缀，两条路等价）。
     */
    private static String originalToolName(org.springframework.ai.tool.ToolCallback c) {
        if (c instanceof org.springframework.ai.mcp.SyncMcpToolCallback sync) {
            return sync.getOriginalToolName();
        }
        return c.getToolDefinition() == null ? null : c.getToolDefinition().name();
    }

    /** MCP 参数模板：config.args（Map 或 [{key,value}] 列表）逐值渲染 {{node.key}}；键为参数名 */
    private static Map<String, Object> renderArgs(WorkflowDsl.Node n, WorkflowRunCtx ctx, OverAllState state) {
        Object raw = n.getConfig() == null ? null : n.getConfig().get("args");
        Map<String, Object> out = new LinkedHashMap<>();
        if (raw instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (e.getKey() == null){ continue; }
                out.put(String.valueOf(e.getKey()), renderValue(e.getValue(), ctx, state));
            }
        } else if (raw instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m && m.get("key") != null) {
                    out.put(String.valueOf(m.get("key")), renderValue(m.get("value"), ctx, state));
                }
            }
        }
        return out;
    }

    /** 参数值渲染：字符串做 {{node.key}} 替换；数字/布尔原样保留（JSON 类型不丢） */
    private static Object renderValue(Object v, WorkflowRunCtx ctx, OverAllState state) {
        if (v instanceof String s){ return render(s, ref -> resolveRef(ref, ctx, state)); }
        return v;
    }

    /** 字符串列表配置（数组或逗号分隔；去空去重保序） */
    private static List<String> cfgStrList(WorkflowDsl.Node n, String key) {
        Object v = n.getConfig() == null ? null : n.getConfig().get(key);
        List<String> out = new ArrayList<>();
        if (v instanceof List<?> list) {
            for (Object o : list) {
                String s = o == null ? "" : String.valueOf(o).trim();
                if (!s.isEmpty() && !out.contains(s)){ out.add(s); }
            }
        } else if (v != null) {
            for (String part : String.valueOf(v).split(",")) {
                String s = part.trim();
                if (!s.isEmpty() && !out.contains(s)){ out.add(s); }
            }
        }
        return out;
    }

    /** 结束节点：渲染 config.outputs（值 = 模板或字面量）写进 state——到达路径与产出均可回放 */
    private Function<OverAllState, NodeOut> endBody(WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return state -> {
            Object outputs = n.getConfig() == null ? null : n.getConfig().get("outputs");
            Map<String, Object> rendered = new LinkedHashMap<>();
            if (outputs instanceof Map<?, ?> m) {
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    String key = String.valueOf(e.getKey());
                    Object v = e.getValue();
                    rendered.put(key, v instanceof String s ? render(s, ref -> resolveRef(ref, ctx, state)) : v);
                }
            }
            return NodeOut.of(rendered);
        };
    }

    // --------------------------------------------------------------------------------------------------
    // 运行支持：身份/配置重放、变量解析渲染、输入快照、出参提取、模型预解析
    // --------------------------------------------------------------------------------------------------

    /**
     * 节点体内的身份与配置重放：线程上已有**同一**身份（顺序执行=触发线程）则不动；
     * 不同/缺失（并行分支跑在 reactor 池）则补设并在 finally 清除。
     * 参数覆盖先存线程现状、finally 原样恢复——不吞触发线程已有的覆盖。
     */
    private <T> T withReplay(WorkflowRunCtx ctx, java.util.function.Supplier<T> body) {
        if (ctx == null){ return body.get(); }
        boolean foreignIdentity = !ctx.uid.equals(com.wenqu.ai.util.RequestUser.uid());
        if (foreignIdentity) {
            com.wenqu.ai.util.RequestUser.set(ctx.uid, ctx.departmentId, ctx.role);
        }
        Map<String, String> prev = configService.currentOverrides();
        configService.clearOverride();
        configService.putOverrides(ctx.baseOverrides);
        // 个人覆盖同口径重放（归属人参数：不带就会读到全局值，个人层覆盖会失真；
        // 重排开关随 baseOverrides 重放；模型按命中库收敛）
        Map<String, String> prevUv = configService.currentUserOverrides();
        configService.clearUserOverrides();
        configService.putUserOverrides(ctx.baseUserOverrides);
        try {
            return body.get();
        } finally {
            configService.clearOverride();
            configService.putOverrides(prev);
            configService.clearUserOverrides();
            configService.putUserOverrides(prevUv);
            if (foreignIdentity){ com.wenqu.ai.util.RequestUser.clear(); }
        }
    }

    /** 引用解析（渲染与输入快照共用）：start.* 取入参，其余取 state 里目标节点的输出键 */
    private static Object resolveRef(String ref, WorkflowRunCtx ctx, OverAllState state) {
        int dot = ref.indexOf('.');
        String owner = ref.substring(0, dot);
        String key = ref.substring(dot + 1);
        if (WorkflowValidator.START_SEMANTIC.equals(owner)) {
            return ctx.inputs.get(key);
        }
        try {
            return state.value(nsKey(owner, key)).orElse(null);
        } catch (Exception e) {
            return null;   // state 异常按缺值渲染为空（校验器已在结构期拦过悬空引用）
        }
    }

    /** 模板渲染（节点体共用）：{{nodeId.key}} → 引用值（null → 空串） */
    static String render(String template, Function<String, Object> lookup) {
        if (template == null || template.isEmpty()){ return template; }
        java.util.regex.Matcher m = VAR_REF.matcher(template);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            Object v = lookup.apply(m.group(1) + "." + m.group(2));
            m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(v == null ? "" : String.valueOf(v)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** 模板/配置片段里的全部引用键（形如 "nodeId.key"，去重保序）——输入快照与条件求值共用 */
    static List<String> refsOf(Object v) {
        List<String> out = new ArrayList<>();
        collectRefs(v, out);
        return out;
    }

    private static void collectRefs(Object v, List<String> out) {
        if (v instanceof String s) {
            java.util.regex.Matcher m = VAR_REF.matcher(s);
            while (m.find()) {
                String ref = m.group(1) + "." + m.group(2);
                if (!out.contains(ref)){ out.add(ref); }
            }
        } else if (v instanceof Map<?, ?> map) {
            for (Object o : map.values()){ collectRefs(o, out); }
        } else if (v instanceof List<?> list) {
            for (Object o : list){ collectRefs(o, out); }
        }
    }

    /** 节点输入快照：配置声明的每个引用 → 渲染时刻的值（trace 展示"这一步拿到的输入"） */
    private static Map<String, Object> inputSnapshot(WorkflowDsl.Node n, WorkflowRunCtx ctx, OverAllState state) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        for (String ref : refsOf(n.getConfig())) {
            snapshot.put(ref, WorkflowRunCtx.truncateForTrace(resolveRef(ref, ctx, state), 200));
        }
        return snapshot;
    }

    /**
     * 从终态提取结束节点出参：按 DSL 中 end 节点顺序收集 state 里该节点的输出键（wf:&lt;id&gt;.&lt;key&gt;）。
     * 未被执行到的 end（state 无其键）自然不出现——多 end 工作流按实际路径产出。
     */
    public Map<String, Object> extractOutputs(WorkflowDsl dsl, OverAllState finalState) {
        Map<String, Object> outputs = new LinkedHashMap<>();
        if (finalState == null){ return outputs; }
        for (WorkflowDsl.Node n : dsl.getNodes()) {
            if (!"end".equals(n.getType())){ continue; }
            Object outputsCfg = n.getConfig() == null ? null : n.getConfig().get("outputs");
            if (outputsCfg instanceof Map<?, ?> m) {
                for (Object k : m.keySet()) {
                    try {
                        finalState.value(nsKey(n.getId(), String.valueOf(k)))
                                .ifPresent(v -> outputs.put(String.valueOf(k), v));
                    } catch (Exception ignored) {
                        // 单键读取失败不拖垮整体出参
                    }
                }
            }
        }
        return outputs;
    }

    /**
     * run 前的模型预解析（fail-fast：不让模型问题拖到节点执行时才炸）：
     * llm 节点 config.modelRef 为空时回落触发者个人默认聊天模型；均无 → 报错引导配置。
     * 统一过 assertUsable（他人个人级供应商拒用）与类型判定（非 chat 引用拒用）。
     */
    public void resolveModels(WorkflowDsl dsl, WorkflowRunCtx ctx) {
        for (WorkflowDsl.Node n : dsl.getNodes()) {
            if (!"llm".equals(n.getType())){ continue; }
            Object v = n.getConfig() == null ? null : n.getConfig().get("modelRef");
            String ref = v == null ? "" : String.valueOf(v).trim();
            if (ref.isEmpty()) {
                com.wenqu.ai.model.User pref = ctx.uid == null || ctx.uid.isBlank()
                        || com.wenqu.ai.util.RequestUser.SYSTEM.equals(ctx.uid)
                        ? null : userMapper.selectById(ctx.uid);
                ref = pref == null || pref.getDefaultModel() == null ? "" : pref.getDefaultModel().trim();
            }
            if (ref.isEmpty()) {
                throw new BizException("节点「" + n.getId() + "」未指定模型，且当前账号未配置个人默认模型"
                        + "（个人设置页 → 模型，或在该节点属性里填 modelRef）");
            }
            modelRegistryService.assertUsable(ref, ctx.uid, ctx.role);
            String type = modelRegistryService.referenceType(ref);
            // chat 闸门放行 omni（全模态本质是对话模型，可对话只是还带视觉/音频）；纯视觉等其他类型维持拒绝
            if (type != null && !"chat".equals(type) && !"omni".equals(type)) {
                throw new BizException("节点「" + n.getId() + "」引用的不是对话模型（" + ref + "，类型 " + type + "）");
            }
            ctx.resolvedModels.put(n.getId(), ref);
        }
    }

    /** 开始节点入参校验：required 且缺失（null/空串）→ fail-loud，逐项报 */
    public static void checkStartInputs(WorkflowDsl dsl, Map<String, Object> inputs) {
        Map<String, Object> provided = inputs == null ? Map.of() : inputs;
        for (WorkflowDsl.Node n : dsl.getNodes()) {
            if (!"start".equals(n.getType())){ continue; }
            Object cfg = n.getConfig() == null ? null : n.getConfig().get("inputs");
            if (!(cfg instanceof List<?> list)){ continue; }
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> m)){ continue; }
                Object key = m.get("key");
                if (key == null){ continue; }
                boolean required = Boolean.TRUE.equals(m.get("required"));
                Object val = provided.get(String.valueOf(key));
                if (required && (val == null || (val instanceof String s && s.isBlank()))) {
                    throw new BizException("开始节点缺少必填入参「" + key + "」");
                }
            }
        }
    }
}
