package com.wenqu.ai.agentx;

import java.util.Map;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.permission.ExecutionPolicy;
import com.wenqu.ai.service.knowledge.KnowledgeRetrievalTool;
import com.wenqu.ai.service.websearch.WebSearchTools;

/**
 * 脚本子调用（run_code 内）的工具执行上下文（从 {@link WenquAgentxTools} 抽出的成员类）。
 *
 * <p>只服务脚本的子调用回程：模型直调那一路由框架自己的权限系统管；脚本里的子调用仍走问渠那条
 * 守卫链（{@code ToolPipelineFactory.wrap}），所以需要有人把「这一轮是谁、本轮挂了哪些工具、
 * 结果往哪登记引用、进度往哪发」交出去。
 *
 * <p><b>审批恒不问人</b>（{@code approvalMode=off}）。这不是放行：装配时已把「登记为执行前需确认」
 * 的工具从脚本清单里剔除（见 {@code WenquAgentxTools#ensureRunCodeTurn}），管线自己也从不放
 * {@code viewerRequired} 那几把进来。少任何一道都会变成「脚本绕过了人」。
 *
 * <p>拆出来的理由：这是一个完整的 {@code ToolTurnContext} 实现，字段全是「本轮」的数据，
 * 与工具面装配（frameworkTools/toolsConfig）不是一回事。
 */
final class AgentxToolTurnContext implements com.wenqu.ai.agent.tool.ToolTurnContext {

        private final AgentxTurnSlot.Turn turn;
        private final AgentxTurnSlot slot;
        private final ChatCommand cmd;
        private final AgentxTurnSlot.Surface surface;
        private final WenquAgentxTools tools;

        AgentxToolTurnContext(WenquAgentxTools tools, AgentxTurnSlot turnSlot, ChatCommand cmd,
                          AgentxTurnSlot.Surface surface) {
            this.tools = tools;
            this.slot = turnSlot;
            this.turn = turnSlot.current();
            this.cmd = cmd;
            this.surface = surface;
        }

        @Override
        public String sessionId() {
            return turn.hooks().sessionId();
        }

        @Override
        public String userId() {
            return turn.hooks().userId();
        }

        @Override
        public String turnId() {
            return turn.turnId();
        }

        @Override
        public boolean directHumanTurn() {
            return com.wenqu.ai.agent.tool.TurnProvenance.isDirectHuman(cmd) && !cmd.isPlanMode();
        }

        @Override
        public boolean userStopped() {
            return tools.stopRequested(cmd);
        }

        @Override
        public int maxToolSteps() {
            return tools.maxToolSteps(cmd);
        }

        /** 子调用有自己的那一摞计数（守卫在 {@code subCallTurnContext} 里换掉这三项），这里如实报 0。 */
        @Override
        public int stepsTaken() {
            return 0;
        }

        @Override
        public void takeStep() {
        }

        @Override
        public String approvalMode() {
            return "off";
        }

        @Override
        public boolean requiresApproval(String toolName) {
            return false;
        }

        @Override
        public long approvalTimeoutMs() {
            return tools.approvalTimeoutMs();
        }

        @Override
        public com.wenqu.ai.agent.tool.ToolApprover approver() {
            return null;
        }

        @Override
        public ExecutionPolicy permissionPolicy() {
            // 脚本子调用不经过主对话轮的工具闸，裁决前同样按会话当前档位对一次源；
            // 本轮身份不符（已换轮/已收口）时不刷新，沿用本上下文捕获的那一轮策略。
            if (slot.current() == turn) {
                ExecutionPolicy fresh = tools.refreshLivePolicy(cmd, slot);
                if (fresh != null) {
                    return fresh;
                }
            }
            return turn.policy();
        }

        @Override
        public Map<String, Object> baseToolContext() {
            return tools.withBaseContext(turn, Map.of());
        }

        @Override
        public Map<com.wenqu.ai.agent.tool.ToolFamily, com.wenqu.ai.agent.tool.ToolEnrichment> enrichments() {
            return Map.of(
                    com.wenqu.ai.agent.tool.ToolFamily.KNOWLEDGE, inv -> knowledgeEntries(),
                    com.wenqu.ai.agent.tool.ToolFamily.WEBSEARCH, inv -> Map.of(
                            WebSearchTools.CTX_SINK, turn.pool().sink()),
                    com.wenqu.ai.agent.tool.ToolFamily.SANDBOX, inv -> tools.sandboxContext(inv.toolName(), turn));
        }

        /** 知识检索工具的本轮落点：注册器=同一个引用池，库界=与主链路同一条解析（不越过智能体绑定）。
         *  追问改写默认关闭（见 {@link KnowledgeTools#KNOWLEDGE_REWRITE_ENABLED}），这里不再注入改写上下文；
         *  调试/评估走各自入口直接调用改写器。 */
        private Map<String, Object> knowledgeEntries() {
            Map<String, Object> m = new java.util.HashMap<>();
            m.put(KnowledgeRetrievalTool.CTX_SOURCE_REGISTRAR, turn.pool().registrar());
            m.put(KnowledgeRetrievalTool.CTX_KB_SCOPE, turn.scope());
            return m;
        }

        @Override
        public String execute(org.springframework.ai.tool.ToolCallback raw, String arguments,
                              Map<String, Object> context, com.wenqu.ai.agent.tool.ToolInvocation inv,
                              int[] attemptsOut) {
            // 子调用跑在 Tomcat/容器回程线程上：身份与本轮检索覆盖不重放，工具侧就是静默空结果
            return tools.asCaller(turn.hooks(), () -> raw.call(arguments,
                    new org.springframework.ai.chat.model.ToolContext(context)));
        }

        @Override
        public void observe(com.wenqu.ai.agent.tool.ToolInvocation inv, String status, String resultOrError) {
            // 子调用不各开顶层卡片（一段脚本扇出 20 次会把过程区刷出 20 行）：
            // 记进 run_code 那张卡的扇出清单由守卫侧的 observe 覆盖，这里不该再做一遍
        }

        @Override
        public void onOutput(com.wenqu.ai.agent.tool.ToolInvocation inv, String delta) {
            if (delta == null){ return; }
            turn.channel().emit(com.wenqu.ai.engine.RunEventType.TOOL_OUTPUT,
                    com.alibaba.fastjson2.JSON.toJSONString(Map.of("name", inv.toolName(), "delta", delta)));
        }

        @Override
        public String decorateResult(com.wenqu.ai.agent.tool.ToolInvocation inv, String result) {
            // MCP 结果注册引用来源：脚本依据 MCP 内容作答时正文才有可点的角标，否则是悬空角标
            if (surface.mcpToolNames().contains(inv.toolName())) {
                return turn.pool().sink().registerMcpCitations(inv.toolName(), result);
            }
            return result;
        }
    }
