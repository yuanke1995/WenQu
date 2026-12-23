package com.wenqu.ai.agent.tool.provider;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.agent.tool.SideEffect;
import com.wenqu.ai.agent.tool.ToolDescriptor;
import com.wenqu.ai.agent.tool.ToolFamily;
import com.wenqu.ai.agent.tool.ToolFamilyProvider;
import com.wenqu.ai.agent.tool.ToolMountContext;
import com.wenqu.ai.model.Goal;
import com.wenqu.ai.service.agents.PresentArtifactTool;
import com.wenqu.ai.service.goal.GoalService;

/**
 * 目标模式模型工具族：{@code create_goal}（对齐 DSH {@code tool-goal}）。
 * <p>模型从任何语言的直接人类请求里推断目标意图；宿主校验 {@code directHumanTurn}（顶层真人轮）
 * 且智能体开启目标模式才挂载/执行；写入走 {@link GoalService#start}（建行入队，调度器轮后起首轮）。
 *
 * @author yuanke
 */
@Component
public class GoalToolProvider implements ToolFamilyProvider {

    /** 工具上下文键：本轮是否顶层真人轮（由工具装配按命令写入） */
    public static final String CTX_DIRECT_HUMAN = "goalDirectHuman";
    /** 工具上下文键：本轮生效智能体 id */
    public static final String CTX_AGENT_ID = "goalAgentId";

    private static final String DESC = "把一件事创建为本会话的目标并持续跨轮推进（目标模式）。"
            + "create_goal may infer goal intent from a direct human request in any language. "
            + "Use it when the user asks for 目标模式 / goal mode, or clearly wants a task completed "
            + "end-to-end across multiple rounds (e.g. 自动推进、一直做到完、持续处理完). "
            + "Do not create for simple one-off questions. After creating, briefly acknowledge and let "
            + "goal rounds continue automatically.";

    /** 延迟取（GoalService 依赖链经 HitlCardStore → ToolRegistry，构造期直接注入会成环）。 */
    private final ObjectProvider<GoalService> goalServiceProvider;

    public GoalToolProvider(ObjectProvider<GoalService> goalServiceProvider) {
        this.goalServiceProvider = goalServiceProvider;
    }

    @Override
    public ToolFamily family() {
        return ToolFamily.GOAL;
    }

    @Override
    public Object holder() {
        return this;
    }

    @Override
    public List<ToolDescriptor> descriptors() {
        return List.of(new ToolDescriptor("create_goal", ToolFamily.GOAL,
                "创建目标", "设为目标", "把一件事交给目标模式，跨轮自动推进直到完成",
                SideEffect.MUTATE, null, false, false));
    }

    @Override
    public List<ToolCallback> callbacks(ToolMountContext mc) {
        if (mc == null || !mc.masterOn() || !mc.directHumanTurn() || !mc.goalEnabled()) {
            return List.of();
        }
        return mountFiltered(mc, this, d -> true);
    }

    @Tool(name = "create_goal", description = DESC)
    public String createGoal(
            @ToolParam(description = "从用户直接请求里提炼出的具体完成目标（objective），不要原样带「用目标模式」等前缀")
            String objective,
            ToolContext toolContext) {
        if (toolContext == null || toolContext.getContext() == null) {
            return "创建目标失败：本轮缺少工具上下文";
        }
        Map<String, Object> ctx = toolContext.getContext();
        if (!Boolean.TRUE.equals(ctx.get(CTX_DIRECT_HUMAN))) {
            return "创建目标失败：只能在用户直接发起的顶层对话里创建目标";
        }
        String sid = str(ctx.get(PresentArtifactTool.CTX_SESSION_ID));
        String uid = str(ctx.get(PresentArtifactTool.CTX_USER_ID));
        if (sid.isBlank() || uid.isBlank()) {
            return "创建目标失败：缺少会话或用户身份";
        }
        String text = objective == null ? "" : objective.trim();
        if (text.isEmpty()) {
            return "创建目标失败：objective 不能为空";
        }
        String agentId = str(ctx.get(CTX_AGENT_ID));
        try {
            Goal goal = goalServiceProvider.getObject().start(sid, uid, agentId.isBlank() ? null : agentId, text, null);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("goalId", goal.getId());
            out.put("objective", goal.getObjective());
            out.put("status", GoalService.QUEUED);
            return JSON.toJSONString(out);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return "创建目标失败：" + e.getMessage();
        }
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }
}
