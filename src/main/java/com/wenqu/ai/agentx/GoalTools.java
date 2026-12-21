package com.wenqu.ai.agentx;

import com.wenqu.ai.service.goal.GoalService;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.DefaultToolResultConverter;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolBase;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.ToolParam;
import reactor.core.publisher.Mono;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 目标模式的两把控制工具：{@code goal_note} 记录权威状态，{@code goal_submit} 提交完成/受阻申请。
 *
 * <p>为什么用工具而不是继续解析回答最后一行：marker 只能表达「我做完了」，留不下证据、计划、
 * 失败尝试与缺口；而跨轮续跑需要的恰恰是这些结构化事实。工具调用进框架的事件账本，也能被
 * Verifier 与审计复用。
 *
 * <p>两把工具常驻注册（框架实例按会话常驻，不能等目标建立后再加工具），执行时按
 * {@link AgentxTurnSlot} 的当前轮号判断是不是目标轮；非目标轮返回一句「没有进行中的目标」，
 * 不产生副作用。
 *
 * @author yuanke
 */
public class GoalTools {

    private static final String NOTE_DESCRIPTION =
            "记录目标推进的权威状态（仅目标模式使用）：计划、已确认事实、产物、阶段。"
                    + "跨轮续跑只认这份状态，不认聊天历史；每轮有实际进展就调用一次。"
                    + "参数都是 JSON 字符串数组或普通文本（数组元素是字符串）。";

    private final GoalService goals;
    private final AgentxTurnSlot slot;

    public GoalTools(GoalService goals, AgentxTurnSlot slot) {
        this.goals = goals;
        this.slot = slot;
    }

    /** 把两把目标控制工具挂进本轮工具持有对象清单（goal_note 走一等 AgentTool，goal_submit 走 @Tool）。 */
    public void registerTools(List<Object> holders) {
        holders.add(this);
        holders.add(new NoteTool(this));
    }

    /** goal_note 的参数包（六个字符串参数，保持原工具 schema 的字段）。 */
    record NoteArgs(String plan, String facts, String artifacts, String stage, String summary,
                    String remaining) {
    }

    /** 记录目标推进的权威状态（由 {@link NoteTool} 的 AgentTool 入口调用）。 */
    String note(NoteArgs args) {
        return goals.recordNote(new GoalService.NoteRecord(
                turnId(), args.plan(), args.facts(), args.artifacts(), args.stage(), args.summary(),
                args.remaining()));
    }

    @Tool(name = "goal_submit",
            description = "提交目标完成/受阻申请（仅目标模式）。平台逐条核验证据才算完成，不凭一句话；做不完不要走完成分支。"
                    + "evidence 是 JSON 数组，元素形如 "


                                            + "{\"kind\":\"artifact\",\"ref\":\"报告.pdf\",\"note\":\"最终交付物\"}，"
            + "kind 取 artifact/file/command/test/url/text。")
    public String submit(
            @ToolParam(name = "summary", description = "交付说明（给人读的摘要）") String summary,
            @ToolParam(name = "evidence", required = false,
                    description = "证据 JSON 数组字符串；artifact/file 优先，command/test 需带 exitCode") String evidence,
            @ToolParam(name = "remaining", required = false,
                    description = "尚未完成的动作/缺口（JSON 字符串数组）") String remaining,
            @ToolParam(name = "blocked", required = false,
                    description = "true=受阻，false/不传=申请完成") Boolean blocked,
            @ToolParam(name = "blockedReason", required = false,
                    description = "受阻原因（blocked=true 时）") String blockedReason) {
        return goals.recordProposal(new GoalService.Proposal(
                turnId(), summary, evidence, remaining, blocked, blockedReason));
    }

    /** 当前轮的 {@code goal:{id}:{n}}；用户轮是普通 UUID，服务端会据此拒绝。 */
    private String turnId() {
        AgentxTurnSlot.Turn t = slot.current();
        return t == null ? null : t.turnId();
    }

    /**
     * {@code goal_note} 的一等工具实现：保持原 {@code @Tool} 方法的名字、说明与扁平参数 schema
     * （六个字符串字段 plan/facts/artifacts/stage/summary/remaining），执行委托给
     * {@link #note(NoteArgs)}。
     */
    public static final class NoteTool extends ToolBase {

        private static final DefaultToolResultConverter CONVERTER = new DefaultToolResultConverter();

        private final GoalTools delegate;

        public NoteTool(GoalTools delegate) {
            super(ToolBase.builder()
                    .name("goal_note")
                    .description(NOTE_DESCRIPTION)
                    .inputSchema(schema())
                    .readOnly(false)
                    .concurrencySafe(true));
            this.delegate = delegate;
        }

        @Override
        public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
            Map<String, Object> input = param.getInput() == null ? Map.of() : param.getInput();
            try {
                String result = delegate.note(new NoteArgs(
                        str(input.get("plan")), str(input.get("facts")), str(input.get("artifacts")),
                        str(input.get("stage")), str(input.get("summary")), str(input.get("remaining"))));
                return Mono.just(CONVERTER.convert(result, String.class));
            } catch (RuntimeException e) {
                return Mono.just(ToolResultBlock.error("Tool execution failed: " + e));
            }
        }

        private static String str(Object value) {
            if (value == null) {
                return null;
            }
            if (value instanceof String s) {
                return s;
            }
            return String.valueOf(value);
        }

        private static Map<String, Object> schema() {
            Map<String, Object> props = new LinkedHashMap<>();
            props.put("plan", prop("当前计划（JSON 字符串数组，如 [\"确认范围\",\"实现\",\"验证\"]）"));
            props.put("facts", prop("本轮新确认的事实（JSON 字符串数组）"));
            props.put("artifacts", prop("本轮产生/更新的产物文件名或产物ID（JSON 字符串数组）"));
            props.put("stage", prop("阶段：EXPLORE/PLAN/EXECUTE/VERIFY/DELIVER，可选"));
            props.put("summary", prop("这一轮的交付说明（一句话）"));
            props.put("remaining", prop("尚未完成/还差的缺口（JSON 字符串数组）；完成检查轮里用它回答“未完成”"));
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            schema.put("properties", props);
            return schema;
        }

        private static Map<String, Object> prop(String description) {
            Map<String, Object> property = new LinkedHashMap<>();
            property.put("type", "string");
            property.put("description", description);
            return property;
        }
    }
}
