package com.wenqu.ai.service.workflow;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 工作流单次运行的<b>显式执行上下文</b>（对齐 {@code SubAgentOrchestrator.RunCtx} 的已验证范式）：
 * 运行期参数不走 ThreadLocal（并行分支会被框架调度到 reactor 线程池，ThreadLocal 全部失效），
 * 而是随 DSL 快照按次编译、节点动作直接闭包本对象（图不复用，故无需 ctxId 经 state 中转的注册表）。
 * <p>
 * 同时承担 trace 收集：每个节点执行完写一条（status/输入输出摘要/耗时/token），
 * 运行结束随 {@code c_ai_workflow_run.node_traces} 落库。
 *
 * @author yuanke
 */
public final class WorkflowRunCtx {

    /** 触发者 uid（检索可见性 / 模型判权 / 运行记录归属） */
    final String uid;
    final String departmentId;
    final String role;
    /**
     * 本次运行所处的工作流嵌套层（0=顶层；1=工作流当工具被智能体调用、其子智能体轮以此继续计数）。
     * 子智能体节点把它带进问答轮的 {@code ChatCommand.wfDepth}——那条轮再调工作流工具或被分派到
     * 绑定工作流时，运行入口据此拒绝超深的嵌套（防环，见 WorkflowService.runForAgent）。
     */
    final int wfDepth;
    /** 本次运行 id（人工审核节点的 PENDING 记录以此关联归属） */
    final String runId;
    /** 触发线程的参数覆盖快照（节点线程内重放；见 ConfigService.currentOverrides 的跨线程口径） */
    final Map<String, String> baseOverrides;
    /**
     * 触发者的个人配置覆盖快照（schema personal 字段；节点线程内重放）。
     * 模型引用只认归属人（personalOnly 键全局层不参与读取）：工作流检索/重排等节点若不带
     * 触发者的个人值，就会退化为"未配置"（拿不到本人登记的模型），故与 baseOverrides 同口径显式携带。
     */
    final Map<String, String> baseUserOverrides;
    /** 开始节点入参（变量引用 {{start.key}} 的取值来源） */
    final Map<String, Object> inputs;
    /** 各 llm 节点预解析的生效模型引用（nodeId → 引用；run 前统一 fail-fast，不让模型问题拖到节点执行时才炸） */
    final Map<String, String> resolvedModels = new LinkedHashMap<>();
    /** 运行期最大步数（图迭代上限，对齐平台工具步数预算语义；兜底防 loop 节点回跳失控） */
    final int maxSteps;
    /**
     * 对话型接入（智能体绑定）的 token 透传通道：非空时 llm 节点改走流式调用，
     * 每个文本块即时交给它（由 ChatService 包装成 SSE token 事件推给前端），
     * 节点输出仍为完整文本——流式只是"边跑边看"，不改变节点语义。
     * 调试运行 / API 触发 / 恢复续跑为 null（无客户端可推，走非流式）。
     */
    final Consumer<String> tokenSink;
    /** 本次运行所属工作区（可空）：运行期临时会话据此打上工作区归属，产物随之前进 */
    String workspaceId;

    // ---- 工作流图片机制（与主问答管线同语义，镜像 ChatService 的 [图片N] 编号口径） ----
    /**
     * 全局图片编号 → 原始 URL（有序；retrieval 节点填充）。
     * 节点把命中块正文里的 [图片]/[图片：描述] 占位替换为全局编号 [图片N：描述]，
     * N = 本列表序号（1 起）。llm 节点的 prompt 拿到编号标记，回答引用 [图片N]，
     * 前端按 images[N-1] 渲染真图——与主链路 renderMd 的消费契约一致。
     */
    final List<String> imageUrls = new ArrayList<>();
    /**
     * 图片列表透传通道（对话型接入）：retrieval 节点完成编号后回调（<b>累计</b>有序原始 URL 列表副本），
     * 由 ChatService 签名后发 SSE image 事件——LLM 开始吐 token 前前端就拿到图片清单，
     * 与主链路"image 事件先于 token"的时序一致。多个 retrieval 节点按完成序各回调一次（每次都带全量）。
     * 调试运行 / API 触发 / 恢复续跑为 null（无客户端可推）。
     */
    final Consumer<List<String>> imageSink;

    // ---- 人工审核的挂起/恢复（快照短路重放方案） ----
    /**
     * 恢复执行时各节点上次运行的<b>全量</b>输出（nodeId → 裸键输出 map；截断前的原值）。
     * 包装层发现某节点有历史输出即短路返回（不再执行节点体）——已完成节点零成本续跑，
     * 只有挂起节点与其下游真正执行。非恢复运行恒为空。
     */
    final Map<String, Map<String, Object>> resumeOutputs = new LinkedHashMap<>();
    /** 审批裁决（nodeId → 批准与否）；审核节点体据此路由 approve/reject 分支 */
    final Map<String, Boolean> approvalDecisions = new LinkedHashMap<>();
    /**
     * 每个成功节点的全量输出登记（nodeId → 裸键输出 map，与 state 同值但不截断）。
     * 挂起时整体序列化进 run.state_snapshot，作为恢复执行的短路依据。
     */
    final Map<String, Map<String, Object>> fullOutputs = new LinkedHashMap<>();

    /** 节点 trace（完成序；同步串行图无并发写，并行图再上锁） */
    final List<Map<String, Object>> traces = new ArrayList<>();
    /**
     * 节点 trace 增量回调（实时进度）。非空时每写一条 trace 立即回调一次，
     * 由运行流服务转成 SSE 事件推给前端——画布"边跑边亮"不依赖跑完后的批量回放。
     * 同步/异步调试运行之外（API、智能体、定时）为 null。
     */
    private volatile Consumer<Map<String, Object>> traceSink;

    /** 安装 trace 增量回调（运行开始前设置；回调异常不得影响执行） */
    void setTraceSink(Consumer<Map<String, Object>> sink) {
        this.traceSink = sink;
    }

    /**
     * 节点开始回调（并发可视化）：节点真正开始执行前回调一次（重试不重复回调；
     * 短路重放的节点不算"开始"）。只进实时流（SSE node_start 事件），<b>不落库不进快照</b>——
     * 进行中状态仅对实时观众有意义，历史回放按完成态 trace 渲染，语义不变。
     */
    private volatile Consumer<Map<String, Object>> nodeStartSink;

    /** 安装节点开始回调（运行开始前设置；回调异常不得影响执行） */
    void setNodeStartSink(Consumer<Map<String, Object>> sink) {
        this.nodeStartSink = sink;
    }

    /** 节点开始事件（与 trace 同款容错：推送异常绝不影响运行本身） */
    void nodeStart(String nodeId, String type) {
        Consumer<Map<String, Object>> sink = this.nodeStartSink;
        if (sink == null){ return; }
        try {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("nodeId", nodeId);
            m.put("type", type);
            m.put("at", System.currentTimeMillis());
            sink.accept(m);
        } catch (Exception ignored) {
            // 推送失败不影响运行本身
        }
    }

    /** 开始时刻（run 总耗时用） */
    final long t0 = System.currentTimeMillis();

    /**
     * trace 摘要截断长度（运行开始时从配置读好显式携带，节点线程不再读配置）。
     * 默认值见 {@code ConfigDefaults} 三常量。
     */
    final int traceInputMax;
    final int traceOutputMax;
    final int traceErrorMax;

    WorkflowRunCtx(String runId, String uid, String departmentId, String role,
                   Map<String, String> baseOverrides, Map<String, String> baseUserOverrides,
                   Map<String, Object> inputs, int maxSteps, Consumer<String> tokenSink,
                   Consumer<List<String>> imageSink,
                   int traceInputMax, int traceOutputMax, int traceErrorMax) {
        this(runId, uid, departmentId, role, baseOverrides, baseUserOverrides, inputs,
                maxSteps, tokenSink, imageSink, traceInputMax, traceOutputMax, traceErrorMax, 0);
    }

    /** 全量重载：wfDepth 为本次运行所处的嵌套层（0=顶层；防环链深，见 WorkflowService.runForAgent） */
    WorkflowRunCtx(String runId, String uid, String departmentId, String role,
                   Map<String, String> baseOverrides, Map<String, String> baseUserOverrides,
                   Map<String, Object> inputs, int maxSteps, Consumer<String> tokenSink,
                   Consumer<List<String>> imageSink,
                   int traceInputMax, int traceOutputMax, int traceErrorMax, int wfDepth) {
        this.runId = runId;
        this.uid = uid;
        this.departmentId = departmentId;
        this.role = role;
        this.baseOverrides = baseOverrides == null ? Map.of() : baseOverrides;
        this.baseUserOverrides = baseUserOverrides == null ? Map.of() : baseUserOverrides;
        this.inputs = inputs == null ? Map.of() : inputs;
        this.maxSteps = maxSteps;
        this.tokenSink = tokenSink;
        this.imageSink = imageSink;
        this.traceInputMax = Math.max(1, traceInputMax);
        this.traceOutputMax = Math.max(1, traceOutputMax);
        this.traceErrorMax = Math.max(1, traceErrorMax);
        this.wfDepth = wfDepth;
    }

    /**
     * 一条节点 trace 的参数包（幂等键：nodeId+完成时刻；字段口径见 c_ai_workflow_run.node_traces）。
     * output 截断进摘要，避免 LLM 长回答把 trace 撑爆（完整输出在 state 里供 end 节点引用）。
     *
     * @param startMs 节点开始执行的相对偏移（t0 - ctx.t0）：与 elapsedMs 合成 [start, start+elapsed]
     *                时间窗，历史页据此重建并行段（完成序本身重建不出重叠）
     */
    record TraceEvent(String nodeId, String type, String status, Map<String, Object> input,
                      Object output, long elapsedMs, long startMs, Integer promptTokens,
                      Integer completionTokens, String error) {
    }

    synchronized void trace(TraceEvent event) {
        String nodeId = event.nodeId();
        String type = event.type();
        String status = event.status();
        Map<String, Object> input = event.input();
        Object output = event.output();
        long elapsedMs = event.elapsedMs();
        long startMs = event.startMs();
        Integer promptTokens = event.promptTokens();
        Integer completionTokens = event.completionTokens();
        String error = event.error();
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("nodeId", nodeId);
        t.put("type", type);
        t.put("status", status);
        if (input != null && !input.isEmpty()){ t.put("input", truncateForTrace(input, traceInputMax)); }
        if (output != null){ t.put("output", truncateForTrace(output, traceOutputMax)); }
        t.put("elapsedMs", elapsedMs);
        t.put("startMs", startMs);
        if (promptTokens != null){ t.put("promptTokens", promptTokens); }
        if (completionTokens != null){ t.put("completionTokens", completionTokens); }
        if (error != null && !error.isBlank()){ t.put("error", abbreviate(error, traceErrorMax)); }
        traces.add(t);
        // 实时进度：节点一完成立即推一条（回调异常绝不能影响执行，故整体兜住）
        Consumer<Map<String, Object>> sink = this.traceSink;
        if (sink != null) {
            try {
                sink.accept(t);
            } catch (Exception ignored) {
                // 推送失败不影响运行本身
            }
        }
    }

    /** trace 落库前的整体快照（JSON 序列化用） */
    synchronized List<Map<String, Object>> tracesSnapshot() {
        return new ArrayList<>(traces);
    }

    /** 递归截断：字符串超限加省略号，容器逐项处理（trace 体积可控）。供引擎的输入快照复用 */
    static Object truncateForTrace(Object v, int max) {
        if (v instanceof String s){ return abbreviate(s, max); }
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?,
                ?> e : m.entrySet()){ out.put(String.valueOf(e.getKey()),
                    truncateForTrace(e.getValue(), max)); }
            return out;
        }
        if (v instanceof List<?> l) {
            List<Object> out = new ArrayList<>();
            for (Object o : l){ out.add(truncateForTrace(o, max)); }
            return out;
        }
        return v;
    }

    static String abbreviate(String s, int max) {
        if (s == null){ return null; }
        return s.length() > max ? s.substring(0, max) + "…（已截断）" : s;
    }
}
