package com.wenqu.ai.service;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.wenqu.ai.common.BizException;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.openai.OpenAiChatOptions;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * LLM 节点执行（从 {@link WorkflowEngine} 抽出）：渲染 prompt → 单步调用 → 回答 + token 用量。
 *
 * <p>三条硬口径：
 * <ul>
 *   <li><b>显式 internalToolExecutionEnabled(false)</b>：chatClient 挂了 ToolCall Advisor，裸调用会抛；
 *       工作流节点是确定性单步执行，不触发工具调用；</li>
 *   <li><b>硬超时</b>：非流式调用丢进等待池带时限取结果——网关挂起不能拖死整个 run；</li>
 *   <li><b>流式只影响「边跑边看」</b>：{@code tokenSink} 非空时逐块推给前端，节点输出仍是完整文本，
 *       语义与下游引用不变。sink 抛错（SSE 已断）不打断节点执行。</li>
 * </ul>
 *
 * <p>流式分支用 latch 等结束而不用 Flux 阻塞迭代：节点体跑在图调度线程上，阻塞式迭代在响应式
 * 调度器里会被拒（IllegalStateException），subscribe + await 是确定性做法。
 */
final class WorkflowLlmNode {

    /**
     * 单节点 LLM 调用的默认结束等待上限（秒）：只防"网关连上却永不结束"的悬挂，
     * 不是节点超时策略的主体——节点 config.timeoutSeconds 可按节点覆盖（1~3600）。
     */
    private static final int DEFAULT_TIMEOUT_SECONDS = 600;

    /** LLM 节点的超时等待池：非流式调用丢进来带时限等待（daemon cached，并发 = 并发 LLM 节点数） */
    private static final java.util.concurrent.ExecutorService LLM_POOL =
            java.util.concurrent.Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "wf-llm");
                t.setDaemon(true);
                return t;
            });

    /** 宿主出口：模型客户端与引用解析（都在 WorkflowEngine 上）。 */
    interface Host {
        ChatClient chatClient();

        Object resolveRef(String ref, WorkflowRunCtx ctx, OverAllState state);
    }

    /** 节点级 LLM 超时（config.timeoutSeconds，1~3600；未声明用默认 600）。 */
    static int timeoutSeconds(WorkflowDsl.Node n) {
        return WorkflowNodeConfig.cfgInt(n, "timeoutSeconds", DEFAULT_TIMEOUT_SECONDS, 1, 3600);
    }

    Function<OverAllState, WorkflowEngine.NodeOut> body(Host host, WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return state -> {
            String prompt = WorkflowEngine.render(WorkflowNodeConfig.cfgStr(n, "prompt", true),
                    ref -> host.resolveRef(ref, ctx, state));
            if (ctx != null && ctx.tokenSink != null) {
                try {
                    return streaming(host, n, ctx, prompt);
                } catch (BizException e) {
                    throw e;
                } catch (Exception e) {
                    throw new BizException("节点「" + n.getId() + "」LLM 流式调用失败（"
                            + ctx.resolvedModels.get(n.getId()) + "）：" + e.getMessage());
                }
            }
            return blocking(host, n, ctx, prompt);
        };
    }

    /** 非流式：带硬超时（丢进等待池带时限取结果），网关挂起不拖死整个 run。 */
    private static WorkflowEngine.NodeOut blocking(Host host, WorkflowDsl.Node n, WorkflowRunCtx ctx, String prompt) {
        String model = ctx.resolvedModels.get(n.getId());
        double temperature = temperatureOf(n, ctx);
        int timeoutSeconds = timeoutSeconds(n);
        String answer;
        Integer pTok = null, cTok = null;
        try {
            java.util.concurrent.Future<org.springframework.ai.chat.model.ChatResponse> future =
                    LLM_POOL.submit(() -> host.chatClient().prompt()
                            .user(prompt)
                            .options(OpenAiChatOptions.builder()
                                    .model(model)
                                    .temperature(temperature)
                                    .internalToolExecutionEnabled(false)
                                    .build())
                            .call()
                            .chatResponse());
            org.springframework.ai.chat.model.ChatResponse resp = await(future, n, timeoutSeconds);
            answer = resp == null || resp.getResult() == null || resp.getResult().getOutput() == null
                    ? "" : resp.getResult().getOutput().getText();
            Usage usage = resp == null || resp.getMetadata() == null ? null : resp.getMetadata().getUsage();
            if (usage != null) {
                pTok = usage.getPromptTokens();
                cTok = usage.getCompletionTokens();
            }
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException("节点「" + n.getId() + "」LLM 调用失败（" + model + "）：" + e.getMessage());
        }
        Map<String, Object> trace = new LinkedHashMap<>();
        trace.put("model", model);
        trace.put("answer", answer == null ? "" : answer);
        return new WorkflowEngine.NodeOut(Map.of("answer", answer == null ? "" : answer), pTok, cTok, trace);
    }

    private static org.springframework.ai.chat.model.ChatResponse await(
            java.util.concurrent.Future<org.springframework.ai.chat.model.ChatResponse> future,
            WorkflowDsl.Node n, int timeoutSeconds) throws Exception {
        try {
            return future.get(timeoutSeconds, java.util.concurrent.TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException te) {
            future.cancel(true);
            throw new BizException("节点「" + n.getId() + "」LLM 调用超时（" + timeoutSeconds
                    + " 秒；可在节点属性里调 timeoutSeconds）");
        } catch (java.util.concurrent.ExecutionException ee) {
            Throwable c = ee.getCause() != null ? ee.getCause() : ee;
            throw c instanceof Exception ex ? ex : ee;
        }
    }

    /** 流式分支：文本块即时进 sink、同时累积成完整回答；末块 metadata 有 usage 则取真实 token 数。 */
    private static WorkflowEngine.NodeOut streaming(Host host, WorkflowDsl.Node n, WorkflowRunCtx ctx,
                                                    String prompt) {
        String model = ctx.resolvedModels.get(n.getId());
        StreamAccumulator acc = new StreamAccumulator(ctx);
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<Throwable> failure =
                new java.util.concurrent.atomic.AtomicReference<>();
        host.chatClient().prompt()
                .user(prompt)
                .options(OpenAiChatOptions.builder()
                        .model(model)
                        .temperature(temperatureOf(n, ctx))
                        .internalToolExecutionEnabled(false)
                        .build())
                .stream()
                .chatResponse()
                .subscribe(resp -> acc.accept(resp), e -> {
                    failure.set(e);
                    latch.countDown();
                }, latch::countDown);
        int timeoutSeconds = timeoutSeconds(n);
        try {
            if (!latch.await(timeoutSeconds, java.util.concurrent.TimeUnit.SECONDS)) {
                throw new BizException("节点「" + n.getId() + "」LLM 流式调用超时（"
                        + timeoutSeconds + " 秒无结束信号；可在节点属性里调 timeoutSeconds）");
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new BizException("节点「" + n.getId() + "」LLM 流式调用被中断");
        }
        if (failure.get() != null) {
            Throwable e = failure.get();
            throw new BizException("节点「" + n.getId() + "」LLM 调用失败（" + model + "）：" + e.getMessage());
        }
        String answer = acc.text();
        Map<String, Object> trace = new LinkedHashMap<>();
        trace.put("model", model);
        trace.put("answer", answer);
        trace.put("streamed", true);
        return new WorkflowEngine.NodeOut(Map.of("answer", answer), acc.promptTokens(), acc.completionTokens(), trace);
    }

    /** 流式累积：文本拼接 + token 用量 + 即时回调（sink 抛错不打断节点执行）。 */
    private static final class StreamAccumulator {
        private final WorkflowRunCtx ctx;
        private final StringBuilder full = new StringBuilder();
        private Integer promptTokens;
        private Integer completionTokens;

        StreamAccumulator(WorkflowRunCtx ctx) {
            this.ctx = ctx;
        }

        void accept(org.springframework.ai.chat.model.ChatResponse resp) {
            Usage usage = resp == null || resp.getMetadata() == null ? null : resp.getMetadata().getUsage();
            if (usage != null) {
                promptTokens = positiveOrNull(usage.getPromptTokens(), promptTokens);
                completionTokens = positiveOrNull(usage.getCompletionTokens(), completionTokens);
            }
            String delta = deltaOf(resp);
            if (delta.isEmpty()) return;
            full.append(delta);
            try {
                ctx.tokenSink.accept(delta);
            } catch (Exception ignore) {
                // sink 抛错（SSE 通道已断）不打断节点执行：图仍需收口，最终回答照常落库
            }
        }

        private static Integer positiveOrNull(Integer v, Integer fallback) {
            return v != null && v > 0 ? v : fallback;
        }

        /** 单帧增量文本（非 AssistantMessage 帧——如纯 metadata 末帧——视为空）。 */
        private static String deltaOf(org.springframework.ai.chat.model.ChatResponse resp) {
            Object out = resp == null || resp.getResult() == null ? null : resp.getResult().getOutput();
            if (!(out instanceof org.springframework.ai.chat.messages.AssistantMessage am)) return "";
            return am.getText() == null ? "" : am.getText();
        }

        String text() {
            return full.toString();
        }

        Integer promptTokens() {
            return promptTokens;
        }

        Integer completionTokens() {
            return completionTokens;
        }
    }

    /** 温度：节点覆盖优先，缺省跟运行上下文里的全局值。 */
    private static double temperatureOf(WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        Object t = n.getConfig() == null ? null : n.getConfig().get("temperature");
        return t instanceof Number num ? num.doubleValue() : ctx.defaultTemperature;
    }
}
