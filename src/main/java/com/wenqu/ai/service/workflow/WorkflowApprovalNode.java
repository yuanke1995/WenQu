package com.wenqu.ai.service.workflow;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.wenqu.ai.mapper.ToolApprovalMapper;
import com.wenqu.ai.model.ToolApproval;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * 工作流人工审核节点体：挂起-快照-短路重放（无裁决落 PENDING 并抛挂起，有裁决路由 approve/reject）。
 *
 * <p>从 {@link WorkflowEngine} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Component
@RequiredArgsConstructor
public class WorkflowApprovalNode {

    private final ToolApprovalMapper toolApprovalMapper;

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
    Function<OverAllState, WorkflowEngine.NodeOut> approvalBody(WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return state -> {
            Boolean decision = ctx.approvalDecisions.get(n.getId());
            if (decision != null) {
                return decidedOut(decision);
            }
            String prompt = WorkflowExprSupport.render(WorkflowNodeConfig.cfgStr(n, "prompt", true),
                    ref -> WorkflowExprSupport.resolveRef(ref, ctx, state));
            int timeoutSeconds = WorkflowNodeConfig.cfgInt(n, "timeoutSeconds", 120, 30, 86_400);
            ToolApproval rec = new ToolApproval();
            rec.setId(UUID.randomUUID().toString());
            rec.setSessionId(ctx.runId);                 // 审批记录的 sessionId 语义 = 工作流运行 id
            rec.setUserId(ctx.uid);                      // 仅运行发起人可裁决
            rec.setToolName("workflow:" + n.getId());
            rec.setStatus("PENDING");
            rec.setRequestArgs(com.alibaba.fastjson2.JSON.toJSONString(
                    Map.of("prompt", prompt, "timeoutSeconds", timeoutSeconds)));
            rec.setCreatedAt(LocalDateTime.now());
            toolApprovalMapper.insert(rec);
            Map<String, Object> traceOut = new LinkedHashMap<>();
            traceOut.put("prompt", prompt);
            traceOut.put("approvalId", rec.getId());
            traceOut.put("timeoutSeconds", timeoutSeconds);
            throw new WorkflowSuspendException(rec.getId(), n.getId(), traceOut);
        };
    }

    /** 已有裁决：路由到 approve/reject 分支并带 trace。 */
    private static WorkflowEngine.NodeOut decidedOut(Boolean decision) {
        String route = decision ? "approve" : "reject";
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("route", route);
        Map<String, Object> trace = new LinkedHashMap<>();
        trace.put("branch", route);
        trace.put("decision", decision ? "approved" : "rejected");
        return new WorkflowEngine.NodeOut(output, null, null, trace);
    }
}
