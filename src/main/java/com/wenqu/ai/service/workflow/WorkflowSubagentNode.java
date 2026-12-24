package com.wenqu.ai.service.workflow;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.springframework.stereotype.Component;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.SessionMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.service.agents.AgentService;
import com.wenqu.ai.service.chat.ChatService;
import com.wenqu.ai.service.chat.CollectingSseEmitter;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.chat.TurnSource;
import lombok.RequiredArgsConstructor;

/**
 * 工作流子智能体节点体：复用 ChatService.chat 全管线，经 CollectingSseEmitter 收集回答并清理临时会话。
 *
 * <p>从 {@link WorkflowEngine} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Component
@RequiredArgsConstructor
public class WorkflowSubagentNode {

    private final ConfigService configService;
    private final AgentService agentService;
    private final ChatService chatService;
    private final SessionService sessionService;
    private final SessionMapper sessionMapper;
    private final WorkflowRuntimeSupport runtimeSupport;

    // ----subagent ----

    /**
     * 子智能体节点：委派指定智能体作答——复用 ChatService.chat 全管线（智能体的知识库范围/
     * 工具/技能原样生效），身份按触发者装载（可见性按调用者），回答经 CollectingSseEmitter 收集。
     * 会话为<b>临时会话</b>：跑完即删（软删可审计），回答留在 trace 与 state，不污染会话列表。
     */
    Function<OverAllState, WorkflowEngine.NodeOut> subagentBody(WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return state -> {
            String agentId = WorkflowNodeConfig.cfgStr(n, "agentId", true);
            String prompt = WorkflowExprSupport.render(WorkflowNodeConfig.cfgStr(n, "prompt", true),
                    ref -> WorkflowExprSupport.resolveRef(ref, ctx, state));
            String modelRef = WorkflowNodeConfig.cfgStr(n, "modelRef", false);   // 空 → 走触发者个人默认（管线内解析）
            Agent agent = runtimeSupport.withReplay(ctx, () -> agentService.resolveForTurn(agentId, null));
            if (agent == null) {
                throw new BizException("节点「" + n.getId() + "」智能体不存在或对当前用户不可见");
            }
            int timeoutMs = runtimeSupport.withReplay(ctx,
                    () -> Math.max(30_000, configService.getInt("workflow.subagentTimeoutMs", 3_600_000)));
            String sessionId = sessionService.createTempSession(ctx.uid);
            // 工作流挂工作区：运行期临时会话也归到该工作区（产物由 session 反推 project，跑完删会话不影响产物归属）
            if (ctx.workspaceId != null && !ctx.workspaceId.isBlank()) {
                sessionMapper.update(null,
                        new LambdaUpdateWrapper<Session>()
                                .eq(Session::getId, sessionId)
                                .set(Session::getWorkspaceId, ctx.workspaceId));
            }
            CollectingSseEmitter sink = new CollectingSseEmitter();
            try {
                return runSubagent(new SubagentRun(
                        n, ctx, agentId, prompt, modelRef, agent, timeoutMs, sessionId, sink));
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

    /** 子智能体节点运行的参数包（节点、上下文、智能体配置、超时与会话/收集器）。 */
    private record SubagentRun(WorkflowDsl.Node n, WorkflowRunCtx ctx, String agentId, String prompt,
                               String modelRef, Agent agent, int timeoutMs, String sessionId,
                               CollectingSseEmitter sink) {
    }

    /** 跑子智能体会话并校验超时/错误/空回答，成功返回节点输出。 */
    private WorkflowEngine.NodeOut runSubagent(SubagentRun run) {
        WorkflowDsl.Node n = run.n();
        WorkflowRunCtx ctx = run.ctx();
        String agentId = run.agentId();
        String prompt = run.prompt();
        String modelRef = run.modelRef();
        Agent agent = run.agent();
        int timeoutMs = run.timeoutMs();
        String sessionId = run.sessionId();
        CollectingSseEmitter sink = run.sink();
        runtimeSupport.withReplay(ctx, () -> {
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
        return new WorkflowEngine.NodeOut(Map.of("answer", answer), null, null, trace);
    }
}
