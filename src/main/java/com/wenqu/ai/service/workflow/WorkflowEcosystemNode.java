package com.wenqu.ai.service.workflow;

import com.alibaba.fastjson2.JSON;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.skill.SkillRef;
import com.wenqu.ai.skill.WenquSkillRepository;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.skill.AgentSkill;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.mcp.SyncMcpToolCallback;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import com.wenqu.ai.service.mcp.McpClientService;

/**
 * 工作流生态节点体：skill（注入技能全文）与 mcp（直调 MCP 工具，走聊天守卫链之外的旁路）。
 *
 * <p>从 {@link WorkflowEngine} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Component
@RequiredArgsConstructor
public class WorkflowEcosystemNode {

    private final WenquSkillRepository skillRepository;
    private final McpClientService mcpClientService;
    private final WorkflowRuntimeSupport runtimeSupport;

    // ---- skill / mcp（生态节点） ----

    /**
     * 技能节点：把所选技能的<b>全文</b>注入下游上下文（与聊天「+」菜单里点名技能同一约定，
     * 见 {@code AgentscopeChatEngine.pickedSkillsText}）——输出 {@code text}，下游 llm 节点用
     * {@code {{skill_1.text}}} 引用即可让模型按技能要求作答。
     * <p>
     * 技能按归属人解析（内置技能 + 本人技能目录，同名以本人版为准）：名字取不到即 fail-loud，不静默降级。
     * 正文按平台常量 {@code ConfigDefaults.SKILL_MAX_FILE_CHARS} 截断（与聊天里点名技能同一口径），防止一篇长技能吃掉下游节点的预算。
     */
    Function<OverAllState, WorkflowEngine.NodeOut> skillBody(WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return state -> {
            List<String> names = WorkflowExprSupport.cfgStrList(n, "skills");
            if (names.isEmpty()) {
                throw new BizException("节点「" + n.getId() + "」未选择任何技能");
            }
            StringBuilder sb = new StringBuilder();
            List<String> loaded = new ArrayList<>();
            int maxChars = ConfigDefaults.SKILL_MAX_FILE_CHARS;
            for (String refText : names) {
                SkillRef parsed = SkillRef.parse(refText);
                String name = parsed.filterName();
                String content = resolveSkillContent(n, ctx, refText);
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
            return new WorkflowEngine.NodeOut(Map.of("text", text, "skills", loaded), null, null, trace);
        };
    }

    /** 按当前用户解析技能正文。 */
    private String resolveSkillContent(WorkflowDsl.Node n, WorkflowRunCtx ctx, String refText) {
        return runtimeSupport.withReplay(ctx, () -> {
            var entry = skillRepository.resolveRef(
                    RuntimeContext.builder().userId(ctx.uid).sessionId("workflow").build(),
                    "workflow", refText);
            AgentSkill sk = entry == null ? null : entry.skill();
            return sk == null ? null : sk.getSkillContent();
        });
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
    Function<OverAllState, WorkflowEngine.NodeOut> mcpBody(WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return state -> {
            String server = WorkflowNodeConfig.cfgStr(n, "server", true);
            String tool = WorkflowNodeConfig.cfgStr(n, "tool", true);
            Map<String, Object> args = WorkflowExprSupport.renderArgs(n, ctx, state);
            List<ToolCallback> callbacks =
                    runtimeSupport.withReplay(ctx, () -> mcpClientService.toolCallbacks(ctx.uid, Set.of(server)));
            ToolCallback target = callbacks.stream()
                    .filter(c -> tool.equals(originalToolName(c)))
                    .findFirst().orElse(null);
            if (target == null) {
                throw new BizException("节点「" + n.getId() + "」在 MCP 服务「" + server + "」下找不到工具「" + tool
                        + "」（服务未启用、连接失败、不属于当前用户，或该服务没有同名工具）");
            }
            String result = callTool(n, ctx, target, args, tool);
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
            return new WorkflowEngine.NodeOut(Map.of("result", result, "server", server, "tool", tool),
                    null, null, trace);
        };
    }

    /** 调用 MCP 工具并把失败包成节点级文案；null 结果归一为空串。 */
    private String callTool(WorkflowDsl.Node n, WorkflowRunCtx ctx, ToolCallback target,
                            Map<String, Object> args, String tool) {
        String result;
        try {
            result = runtimeSupport.withReplay(ctx, () -> target.call(JSON.toJSONString(args)));
        } catch (Exception e) {
            throw new BizException("节点「" + n.getId() + "」调用 MCP 工具「" + tool + "」失败："
                    + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
        return result == null ? "" : result;
    }

    /**
     * 回调的裸工具名（MCP server 报的名字）：{@code SyncMcpToolCallback.getOriginalToolName()}。
     * 非 MCP 来源的回调没有这个方法，退回 {@code getToolDefinition().name()}（此时无前缀，两条路等价）。
     */
    private static String originalToolName(ToolCallback c) {
        if (c instanceof SyncMcpToolCallback sync) {
            return sync.getOriginalToolName();
        }
        return c.getToolDefinition() == null ? null : c.getToolDefinition().name();
    }
}
