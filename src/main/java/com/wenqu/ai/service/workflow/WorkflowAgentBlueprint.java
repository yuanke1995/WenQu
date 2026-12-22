package com.wenqu.ai.service.workflow;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.Agent;

/**
 * 「智能体委派编排 → 工作流 DSL」的一键转换（从 {@link WorkflowService#createFromAgent} 抽出）。
 *
 * <p>转换语义：{@code subAgentIds} 的并行委派 → start 扇出 N 个 subagent 节点（各自委派对应子智能体、
 * prompt 均取用户问题）→ template 节点聚合各视角 → llm 总结 → end。
 * 子智能体自身的提示词/知识库范围在问答管线内生效（与主链路委派编排一致），转换不复制内容——
 * 复制会让两份配置各自漂移。
 * <p>工作流节点里的 {@code agentId} 是用户在画布上显式连的，不属于模型自主派遣，
 * 不受 {@code subAgentIds} 默认空=不派遣的新口径影响；清单为空时本转换直接报「未配置委派编排」。
 *
 * <p>可见性：主智能体与全部子智能体都须对当前用户可读，不可见的委派关系<b>不静默裁剪</b>——
 * 少一个子智能体就少一路视角，静默生成一份"看起来对但缺人"的工作流比报错更糟。
 *
 * <p>拆出来的理由：这是一段纯 DSL 拼装 + 可见性校验，与运行/发布/触发无关。
 */
final class WorkflowAgentBlueprint {

    /** 宿主出口：智能体读取（resolveForTurn 已含「对当前用户可见」判权）。 */
    interface Host {
        Agent resolveAgent(String agentId);
    }

    /**
     * 把智能体的委派编排转成工作流 DSL 并创建。
     *
     * @param create 创建动作（名称/描述/DSL），由 WorkflowService 提供（复用其校验与落库）
     */
    com.wenqu.ai.model.Workflow fromAgent(Host host, String agentId,
                                          TriFunction<String, String, String, com.wenqu.ai.model.Workflow> create) {
        Agent agent = host.resolveAgent(agentId);
        if (agent == null) {
            throw new BizException(404, "智能体不存在或对当前用户不可见");
        }
        List<String> subIds = WorkflowDslCodecs.splitCsv(agent.getSubAgentIds());
        if (subIds.isEmpty()) {
            throw new BizException("智能体「" + agent.getName() + "」未配置委派编排（子智能体为空），没有可转换的编排关系");
        }
        Map<String, Agent> subs = loadVisibleSubs(host, subIds);
        WorkflowDsl dsl = buildDsl(subs);
        return create.apply(agent.getName() + " · 编排转工作流",
                "由智能体「" + agent.getName() + "」的委派编排（" + subs.size() + " 个子智能体并行）一键转换；"
                        + "可在画布继续调整（改用模板节点直接拼接、或给总结节点指定模型）。",
                dsl.toJson());
    }

    /** 子智能体逐个可见性校验（顺带拿名称做节点标注；不可见 = 编排关系对当前用户不完整）。 */
    private static Map<String, Agent> loadVisibleSubs(Host host, List<String> subIds) {
        Map<String, Agent> subs = new LinkedHashMap<>();
        for (String sid : subIds) {
            Agent sub = host.resolveAgent(sid);
            if (sub == null) {
                throw new BizException("子智能体（" + sid + "）不存在或对当前用户不可见，无法转换完整编排");
            }
            subs.put(sid, sub);
        }
        return subs;
    }

    /** start 扇出 → subagent×N → template 聚合 → llm 总结 → end。 */
    private static WorkflowDsl buildDsl(Map<String, Agent> subs) {
        List<WorkflowDsl.Node> nodes = new ArrayList<>();
        nodes.add(startNode());
        StringBuilder tpl = new StringBuilder();
        int i = 0;
        for (Agent sub : subs.values()) {
            i++;
            nodes.add(subAgentNode("sub_" + i, sub));
            tpl.append("【").append(sub.getName()).append("】\n{{sub_").append(i).append(".answer}}\n\n");
        }
        nodes.add(templateNode(tpl.toString().trim()));
        nodes.add(summaryNode());
        nodes.add(endNode());
        WorkflowDsl dsl = new WorkflowDsl();
        dsl.setNodes(nodes);
        dsl.setEdges(edges(subs.size()));
        return dsl;
    }

    private static WorkflowDsl.Node startNode() {
        WorkflowDsl.Node start = new WorkflowDsl.Node();
        start.setId("start");
        start.setType("start");
        start.setPosition(WorkflowDslCodecs.pos(0));
        start.configPut("inputs", List.of(Map.of("key", "question", "type", "string", "required", true)));
        return start;
    }

    private static WorkflowDsl.Node subAgentNode(String id, Agent sub) {
        WorkflowDsl.Node n = new WorkflowDsl.Node();
        n.setId(id);
        n.setType("subagent");
        n.setPosition(WorkflowDslCodecs.pos(1));
        n.configPut("agentId", sub.getId());
        n.configPut("prompt", "{{start.question}}");
        return n;
    }

    private static WorkflowDsl.Node templateNode(String template) {
        WorkflowDsl.Node n = new WorkflowDsl.Node();
        n.setId("template_1");
        n.setType("template");
        n.setPosition(WorkflowDslCodecs.pos(2));
        n.configPut("template", template);
        return n;
    }

    private static WorkflowDsl.Node summaryNode() {
        WorkflowDsl.Node n = new WorkflowDsl.Node();
        n.setId("llm_sum");
        n.setType("llm");
        n.setPosition(WorkflowDslCodecs.pos(3));
        n.configPut("prompt", "以下是多个智能体对同一问题的各自回答：\n\n{{template_1.text}}"
                + "\n\n请综合各视角（去重、消解冲突）给出一条最终回答，不要逐条罗列原文。");
        return n;
    }

    private static WorkflowDsl.Node endNode() {
        WorkflowDsl.Node n = new WorkflowDsl.Node();
        n.setId("end_1");
        n.setType("end");
        n.setPosition(WorkflowDslCodecs.pos(4));
        n.configPut("outputs", Map.of("answer", "{{llm_sum.answer}}"));
        return n;
    }

    private static List<WorkflowDsl.Edge> edges(int subCount) {
        List<WorkflowDsl.Edge> edges = new ArrayList<>();
        for (int k = 1; k <= subCount; k++) {
            edges.add(WorkflowDslCodecs.edge("start", "sub_" + k));
            edges.add(WorkflowDslCodecs.edge("sub_" + k, "template_1"));
        }
        edges.add(WorkflowDslCodecs.edge("template_1", "llm_sum"));
        edges.add(WorkflowDslCodecs.edge("llm_sum", "end_1"));
        return edges;
    }

    /** 三参创建函数（Java 无内建三参函数式接口）。 */
    interface TriFunction<A, B, C, R> {
        R apply(A a, B b, C c);
    }
}
