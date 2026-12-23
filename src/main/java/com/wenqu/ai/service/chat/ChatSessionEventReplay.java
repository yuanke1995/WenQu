package com.wenqu.ai.service.chat;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;
import com.wenqu.ai.engine.RunEventType;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.model.SessionEvent;
import com.wenqu.ai.vo.hitl.HitlEventItemVo;
import com.wenqu.ai.vo.hitl.HitlEventTurnVo;
import com.wenqu.ai.vo.hitl.HitlSessionEventsVo;
import com.wenqu.ai.service.session.SessionEventService;

/**
 * 会话事件账本回放协作者：按轮/按会话分组回放账本事件，并把账本行转成带摘要的回放条目。
 *
 * <p>从 {@link ChatService} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Component
public class ChatSessionEventReplay {

    /**
     * 事件账本里适合带上小对象的卡片类事件：产物、提问、审批、计划、派遣路由。
     * 只在载荷不超过 1500 字时解析——大计划不整段塞进回放响应。
     */
    /** 历史账本遗留事件名（已不再实时发出，仅回放旧记录时保留对象解析）。 */
    private static final String LEGACY_SUBAGENT_ROUTE = "subagent_route";

    private static final Set<String> LEDGER_OBJECT_EVENT_TYPES = Set.of(
            RunEventType.ARTIFACT.sseName(), RunEventType.ASK_USER.sseName(),
            RunEventType.APPROVAL_REQUIRED.sseName(), RunEventType.PLAN.sseName(),
            RunEventType.DEEP_PLAN_APPROVAL.sseName(), RunEventType.AGENT_DELEGATED.sseName(),
            RunEventType.AGENT_CONSULTED.sseName(), LEGACY_SUBAGENT_ROUTE);

    private final SessionEventService sessionEventService;

    public ChatSessionEventReplay(SessionEventService sessionEventService) {
        this.sessionEventService = sessionEventService;
    }

    /**
     * 会话事件账本的<b>分轮回放</b>（{@code GET /session/{id}/events} 的实现）。
     * <p>按会话取最近 200 条（写入序倒序）→ 按 turnId 分组（最新轮在前）→ 组内翻回发生顺序。
     * <p>带 {@code turn} 时改为<b>只看那一轮</b>（逐气泡「过程」的取数，按消息行的 turnId 精确取，正序）：
     * 会话级列表回答「这几轮跑了什么」，按轮回答「这一条回答怎么跑出来的」。
     * 载荷只给 240 字摘要：这一份是给人回看「这一轮怎么跑出来的」，不是把原文再存一遍——
     * 完整工具输出走 {@link ToolSpillService} 那套按需读回。
     * <p>账本不参与模型输入（刻意边界，见 {@link SessionEventService}），读口也不改变这一点。
     */
    public HitlSessionEventsVo listSessionEvents(String sessionId, String uid, Integer turns, String turn) {
        // 按轮回放（逐气泡「过程」）：消息行带着 turnId，直接取那一轮、按发生顺序返回，
        // 不必先扫会话最近 200 条再分组——用户点的是这一条回答，不是整个会话
        if (turn != null && !turn.isBlank()) {
            return replaySingleTurn(sessionId, uid, turn);
        }
        int wantTurns = turns == null || turns <= 0 ? 5 : Math.min(turns, 20);
        List<SessionEvent> rows = sessionEventService.listRecent(sessionId, uid, 200);
        LinkedHashMap<String, List<HitlEventItemVo>> groups = groupByTurn(rows);
        List<HitlEventTurnVo> turnsOut = new ArrayList<>();
        for (var g : groups.entrySet()) {
            Collections.reverse(g.getValue());   // 组内回到发生顺序
            turnsOut.add(turnGroup(g.getKey(), g.getValue()));
            if (turnsOut.size() >= wantTurns){ break; }
        }
        return new HitlSessionEventsVo(null, turnsOut, rows.size());
    }

    /** 只看指定轮的账本事件，按发生顺序返回。 */
    private HitlSessionEventsVo replaySingleTurn(String sessionId, String uid, String turn) {
        List<HitlEventItemVo> events = new ArrayList<>();
        for (SessionEvent ev : sessionEventService.listByTurn(sessionId, uid, turn, 200)) {
            events.add(eventItem(ev));
        }
        return new HitlSessionEventsVo(turn,
                events.isEmpty() ? List.of() : List.of(turnGroup(turn, events)),
                events.size());
    }

    /** 按 turnId 分组（保持首次出现顺序）。 */
    private LinkedHashMap<String, List<HitlEventItemVo>> groupByTurn(List<SessionEvent> rows) {
        LinkedHashMap<String, List<HitlEventItemVo>> groups = new LinkedHashMap<>();
        for (SessionEvent ev : rows) {
            String tid = ev.getTurnId() == null ? "" : ev.getTurnId();
            groups.computeIfAbsent(tid, k -> new ArrayList<>()).add(eventItem(ev));
        }
        return groups;
    }

    /** 账本行 → 回放条目（id/类型/时间 + ≤240 字摘要） */
    private HitlEventItemVo eventItem(SessionEvent ev) {
        String p = ev.getPayload() == null ? "" : ev.getPayload();
        String summary = p.length() > 240 ? p.substring(0, 240) + "…" : p;
        ItemData d = new ItemData();
        // 工具行单独把「第几步、成没成、多久」拆出来：对照视图要靠它与回答里的工具卡对上号，
        // 而摘要可能被 240 字正好切在 status 之前——那种情况下前端数不出第几步
        if ("tool".equals(ev.getType())) {
            fillToolData(p, d);
        }
        // 用量/检索是「累计快照」不是单次调用：把整份数值带出来，前端才能按最新态合并、
        // 展开时列逐帧；不再让面板从 240 字摘要里猜。
        if ("usage".equals(ev.getType()) || "retrieved".equals(ev.getType())) {
            fillUsageRetrieval(ev.getType(), p, d);
        }
        // 其余卡片类事件给小对象（有上限）：产物、提问、审批、计划、派遣路由。
        // 上限内才解析，避免把一份大计划整段塞进回放响应。
        if (p.length() <= 1500 && LEDGER_OBJECT_EVENT_TYPES.contains(ev.getType())) {
            d.data = parseJsonQuietly(p);
        }
        // 子智能体运行过程：摘要是给人看的一行话；完整帧流整份带上——
        // 派遣卡上的「完整过程」回放就是从这里懒取的，别的类型不带全量（账本不是原文复读机）
        if ("subagent".equals(ev.getType())) {
            summary = fillSubagentData(p, d, summary);
        }
        return new HitlEventItemVo(
                ev.getId(),
                ev.getType(),
                eventAt(ev),
                summary,
                d.name,
                d.label,
                d.hint,
                d.status,
                d.elapsedMs,
                d.stepId,
                d.startedAtMs,
                d.waitedMs,
                d.argsBrief,
                d.resultBrief,
                d.usage,
                d.retrieval,
                d.data,
                d.agentName,
                d.frameCount,
                d.payload);
    }

    /** 事件时间（毫秒）；无创建时间给 0。 */
    private static long eventAt(SessionEvent ev) {
        return ev.getCreatedAt() == null ? 0L
                : ev.getCreatedAt().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    /** 工具行拆出步骤/状态/耗时与入参输出摘要。 */
    private static void fillToolData(String p, ItemData d) {
        try {
            JSONObject o = JSON.parseObject(p);
            if (o == null){ return; }
            d.name = o.getString("name");
            d.label = o.getString("label");
            d.hint = o.getString("hint");
            d.status = o.getString("status");
            d.elapsedMs = o.get("elapsedMs");
            d.stepId = o.get("stepId");
            d.startedAtMs = o.get("startedAtMs");
            d.waitedMs = o.get("waitedMs");
            // 入参与输出只给摘要：完整那份在消息表的工具卡里，回放不需要再存一遍。
            // 结构化返回（而不是让前端从 240 字 summary 里反解），字段才不会被截断切掉。
            // 只带完整且够短的入参：半截 JSON 前端解不出摘要，反而会把原文当「参数」铺出来
            String args = o.getString("args");
            if (args != null && !args.isBlank() && args.length() <= 200) {
                d.argsBrief = args;
            }
            String result = o.getString("result");
            if (result != null && !result.isBlank()) {
                d.resultBrief = result.length() > 240 ? result.substring(0, 240) + "…" : result;
            }
        } catch (Exception ignore) {
            // 载荷不是 JSON（历史行或被截断）：照旧只给摘要，对照视图少一个编号而已
        }
    }

    /** 用量/检索事件带出整份 JSON。 */
    private static void fillUsageRetrieval(String type, String p, ItemData d) {
        try {
            JSONObject o = JSON.parseObject(p);
            if (o == null){ return; }
            if ("usage".equals(type)) {
                d.usage = o;
            } else {
                d.retrieval = o;
            }
        } catch (Exception ignore) {
            // 历史行截断/非 JSON：退回 summary，界面仍能显示一行原始文本
        }
    }

    /** 子智能体事件：带完整帧流并改写摘要。 */
    private static String fillSubagentData(String p, ItemData d, String summary) {
        try {
            JSONObject o = JSON.parseObject(p);
            if (o == null){ return summary; }
            d.agentName = o.getString("agentName");
            d.status = o.getString("status");
            long ms = o.getLongValue("elapsedMs");
            int n = o.getJSONArray("frames") == null ? 0 : o.getJSONArray("frames").size();
            d.elapsedMs = ms;
            d.frameCount = n;
            d.payload = p;
            return "子智能体运行 · " + (d.agentName == null ? "未知助手" : d.agentName)
                    + " · " + ("done".equals(d.status) ? "完成" : ("timeout".equals(d.status) ? "超时" : "失败"))
                    + " · " + (ms < 1000 ? ms + "ms" : String.format("%.1fs", ms / 1000.0))
                    + " · " + n + " 帧"
                    + (o.getString("error") == null || o.getString("error")
                        .isBlank() ? "" : " · " + o.getString("error"));
        } catch (Exception ignore) {
            // 载荷解析不出（被截断的历史行）：照旧只给原始摘要
            return summary;
        }
    }

    private static Object parseJsonQuietly(String p) {
        try {
            return JSON.parse(p);
        } catch (Exception ignore) {
            // 非 JSON：保留 summary 原文
            return null;
        }
    }

    /** 一组事件 → 一轮（起止时间取首末事件） */
    private HitlEventTurnVo turnGroup(String turnId, List<HitlEventItemVo> events) {
        return new HitlEventTurnVo(
                turnId,
                events.isEmpty() ? 0L : events.get(0).at(),
                events.isEmpty() ? 0L : events.get(events.size() - 1).at(),
                events.size(),
                events);
    }

    /** 回放条目解析后的可选字段集合。 */
    private static final class ItemData {
        private String name;
        private String label;
        private String hint;
        private String status;
        private Object elapsedMs;
        private Object stepId;
        private Object startedAtMs;
        private Object waitedMs;
        private String argsBrief;
        private String resultBrief;
        private Object usage;
        private Object retrieval;
        private Object data;
        private String agentName;
        private Integer frameCount;
        private String payload;
    }
}
