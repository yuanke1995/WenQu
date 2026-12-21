package com.wenqu.ai.service.workflow;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.wenqu.ai.common.BizException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.function.Function;

/**
 * 工作流节点体分派协作者：按节点类型选择对应节点体实现。
 *
 * <p>从 {@link WorkflowEngine} 拆出，收敛单类耦合。
 *
 * @author yuanke
 */
@Component
@RequiredArgsConstructor
public class WorkflowNodeDispatcher {

    private final WorkflowLlmRetrievalHost llmRetrievalHost;
    private final WorkflowHttpHost httpHost;
    private final WorkflowControlNodes controlNodes;
    private final WorkflowApprovalNode approvalNode;
    private final WorkflowKbWriteNode kbWriteNode;
    private final WorkflowCodeNode codeNode;
    private final WorkflowSubagentNode subagentNode;
    private final WorkflowEcosystemNode ecosystemNode;

    /** 按类型分派节点体（start 永不进入：虚拟节点不 addNode） */
    Function<OverAllState, WorkflowEngine.NodeOut> bodyOf(WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return switch (n.getType()) {
            case "llm" -> llmRetrievalHost.llmBody(n, ctx);
            case "retrieval" -> llmRetrievalHost.retrievalBody(n, ctx);
            case "condition" -> controlNodes.routerBody(n, ctx, false);
            case "http" -> httpHost.httpBody(n, ctx);
            case "code" -> codeNode.codeBody(n, ctx);
            case "subagent" -> subagentNode.subagentBody(n, ctx);
            case "approval" -> approvalNode.approvalBody(n, ctx);
            case "loop" -> controlNodes.routerBody(n, ctx, true);
            case "template" -> controlNodes.templateBody(n, ctx);
            case "skill" -> ecosystemNode.skillBody(n, ctx);
            case "mcp" -> ecosystemNode.mcpBody(n, ctx);
            case "kb_write" -> kbWriteNode.kbWriteBody(n, ctx);
            case "end" -> controlNodes.endBody(n, ctx);
            default -> throw new BizException("节点「" + n.getId() + "」类型 " + n.getType() + " 无执行体");
        };
    }
}
