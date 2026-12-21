package com.wenqu.ai.agentx;

import com.wenqu.ai.engine.RunChannel;
import com.wenqu.ai.engine.RunEventType;
import com.wenqu.ai.service.session.SessionEventService;
import com.wenqu.ai.service.agents.TodoBridge;
import com.wenqu.ai.service.agents.TodoService;

/**
 * 任务清单写入器（从 {@link WenquAgentxTools} 抽出的 {@code todoWriter}）。
 *
 * <p>清单只有一份权威真源：框架这一轮活着的 {@code AgentState}。写不进去就当场回错给模型，
 * 不往下走——宁可这轮没有清单，也不能出现「右栏有清单、框架那边没有」的两个真值源
 * （下次进同一会话，模型看到的还是旧的）。会话表那一份只是重启后的回显兜底。
 *
 * <p>拆出来的理由：这是「模型工具 → 框架状态 → 会话表 → 事件账本 → 前端帧」的一条完整写链，
 * 与工具面装配无关；混在一起时，改清单语义要在工具装配代码里翻找。
 */
final class AgentxTodoWriter {

    private final TodoService todoService;
    private final TodoBridge todoBridge;
    private final SessionEventService sessionEventService;

    AgentxTodoWriter(TodoService todoService, TodoBridge todoBridge, SessionEventService sessionEventService) {
        this.todoService = todoService;
        this.todoBridge = todoBridge;
        this.sessionEventService = sessionEventService;
    }

    /** 生成写入器：返回的 WriteFn 供 {@code writeTodo} 工具调用。 */
    TodoService.WriteFn of(RunChannel channel, WenquAgentxTools.TurnHooks hooks) {
        return (items, state) -> {
            var n = todoService.normalize(items);
            if (!n.ok()){ return "错误：清单没有有效条目，每项都要写一句可验收的动作。"; }
            String turnId = hooks.turnId().get();
            // 存储：框架这一轮活着的 AgentState（框架自己 todo_write 的同一份 tasksContext）。
            // 写不进去就不往下走——宁可这轮没有清单，也不能出现「右栏有清单、框架那边没有」
            // 的两个真值源（下次进同一会话模型看到的还是旧的）。
            var written = todoBridge.replace(state, hooks.sessionId(), n.items());
            if (!written.ok()) {
                // 不用 logger：这个类没有 log 字段，而失败原因已经原样回给模型了（工具报错会让它重试，
                // 说清比记一行日志有用）。真要排查，模型的重试内容里就有这句话。
                return "错误：清单写入失败（" + written.reason() + "），本轮未能更新任务清单。";
            }
            String doc = todoBridge.docJson(state, n.items(), turnId);
            if (doc == null){ return "错误：清单写入后读不出条目，本轮未能同步任务清单。"; }
            // 当前步骤：清单里唯一 doing 的那一项（归一后至多一项）。工具卡按它打 stepId，
            // 执行详情据此把工具与产物归到具体步骤；没有 doing 就归 -1（还没进到某一步）
            hooks.step().index(activeIndex(n));
            // 账本留痕：断线后台续跑那一轮，清单也要能事后回放
            sessionEventService.append(hooks.sessionId(), hooks.userId(), turnId, "todo", doc);
            // 会话表那一份只是重启后的回显兜底（权威真源是框架 state；见 TodoBridge 类注释）
            todoService.save(hooks.sessionId(), doc);
            if (channel != null){ channel.emit(RunEventType.TODO, doc); }
            return todoService.describe(n);
        };
    }

    /** 清单里唯一 doing 那项的下标（没有则 -1）。 */
    private static int activeIndex(TodoService.Normalized n) {
        for (int i = 0; i < n.items().size(); i++) {
            if ("doing".equals(n.items().get(i).status())){ return i; }
        }
        return -1;
    }
}
