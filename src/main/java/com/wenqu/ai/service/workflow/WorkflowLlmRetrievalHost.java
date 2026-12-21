package com.wenqu.ai.service.workflow;

import com.alibaba.cloud.ai.graph.OverAllState;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Component;

import java.util.function.Function;
import java.util.function.Supplier;
import com.wenqu.ai.service.knowledge.KbRetrievalParamService;
import com.wenqu.ai.service.retrieval.HybridRetrievalService;
import com.wenqu.ai.service.retrieval.RerankService;

/**
 * 工作流内置 LLM / 检索节点的宿主实现：把引擎依赖适配为节点所需的最小回调。
 *
 * <p>从 {@link WorkflowEngine} 拆出，收敛单类耦合。
 *
 * @author yuanke
 */
@Component
@RequiredArgsConstructor
public class WorkflowLlmRetrievalHost {

    private final ChatClient chatClient;
    private final HybridRetrievalService retrievalService;
    private final RerankService rerankService;
    private final KbRetrievalParamService kbRetrievalParams;
    private final WorkflowRuntimeSupport runtimeSupport;

    private final WorkflowLlmNode llmNode = new WorkflowLlmNode();
    private final WorkflowRetrievalNode retrievalNode = new WorkflowRetrievalNode();

    private final WorkflowLlmNode.Host llmHost = new WorkflowLlmNode.Host() {
        @Override
        public ChatClient chatClient() {
            return chatClient;
        }

        @Override
        public Object resolveRef(String ref, WorkflowRunCtx ctx, OverAllState state) {
            return WorkflowExprSupport.resolveRef(ref, ctx, state);
        }
    };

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
        public <T> T withReplay(WorkflowRunCtx ctx, Supplier<T> body) {
            return runtimeSupport.withReplay(ctx, body);
        }

        @Override
        public Object resolveRef(String ref, WorkflowRunCtx ctx, OverAllState state) {
            return WorkflowExprSupport.resolveRef(ref, ctx, state);
        }
    };

    /** LLM 节点（语义与超时/流式口径见 {@link WorkflowLlmNode}）。 */
    Function<OverAllState, WorkflowEngine.NodeOut> llmBody(WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return llmNode.body(llmHost, n, ctx);
    }

    /** 知识库检索节点（语义见 {@link WorkflowRetrievalNode}）。 */
    Function<OverAllState, WorkflowEngine.NodeOut> retrievalBody(WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return retrievalNode.body(retrievalHost, n, ctx);
    }
}
