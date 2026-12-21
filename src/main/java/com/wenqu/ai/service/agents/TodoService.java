package com.wenqu.ai.service.agents;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Service;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.wenqu.ai.service.session.SessionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 逐步任务清单（todo）：多步任务把"要做哪几件事、做到第几件了"写成一张可见的清单。
 *
 * <p>为什么要有它：一轮长任务里模型调了七八次工具，用户看得见每张工具卡，却看不见
 * "它总共打算做几件事、还剩几件"，跑着跑着就像在原地打转；计划模式那份计划是**一段自由文本**，
 * 批准后整块注入，不维护逐步状态。清单把同一件事变成可勾选的条目。
 *
 * <p>存储口径（刻意）：整表覆盖，权威真源是框架这一轮的 {@code AgentState.tasksContext}
 * （见 {@code TodoBridge}），会话表 {@code c_ai_session.todos} 只留最后写成的那一份做回显兜底
 * （进程重启后框架实例不在本进程，右栏仍要能长出清单）。清单表达的是
 * "现在还剩几步"，不是历史；历次写入由会话事件账本留痕。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TodoService {

    /** 工具上下文键：本轮清单写入器（闭包持有会话与流，落库 + SSE 都在 ChatService 那一侧） */
    public static final String CTX_TODO = "todoWrite";

    /** 单张清单最多条目数：超过就看不出"还剩几步"，也占上下文 */
    static final int MAX_ITEMS = 12;
    /** 单条内容上限（字数）：清单条目是一句话动作，写成段落就说明它不是条目了 */
    static final int MAX_ITEM_CHARS = 200;

    private final SessionService sessionService;

    /** 一条待办：content=要做的事；status=pending|doing|done|failed（failed=试过但放弃了，等用户决定重试或跳过） */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TodoItem(
            @ToolParam(description = "这一项要做的事：一句话、可验收的动作（如「核对共享范围的三种取值」），不要写成段落")
            String content,
            @ToolParam(description = "状态：pending=还没开始，doing=正在做（同时只允许一项），done=已完成，"
                    + "failed=试过但放弃（还要重试就保持 doing，别急着标 failed）")
            String status) {
    }

    /** 清单写入器签名：整表 + 本轮框架的活会话状态 → 回给模型的文本（含被归一/拒绝的说明）。
     * <p>{@code state} 由 {@code SpringAiToolAdapter} 按次调用放进工具上下文（见其 {@code CTX_AGENT_STATE}）：
     * 它是清单的权威存储，没有它就写不进去，只能回一句错让模型知道这一轮没记上。 */
    @FunctionalInterface
    public interface WriteFn {
        String write(List<TodoItem> items, io.agentscope.core.state.AgentState state);
    }

    /**
     * 写入/更新本会话的任务清单（整表替换）。
     */
    @Tool(description = "维护本会话的任务清单，整表替换：每次都传完整清单，不是只传变化的那几项。"
            + "只在任务会跨轮推进、且用户会想知道「做到第几步了」时调用：需要用户等待/审批/回答、"
            + "中途可能被打断后接着做、或有多个可分别验收的交付物。"
            + "一次性问答、几步命令就能做完、同一轮内能一口气做完的连续操作都不要调用——清单只会变成噪声。"
            + "它只把进度摆给用户看，不需要用户点确认。"
            + "用法：决定用清单时先写一份 pending 清单（≤" + MAX_ITEMS + " 项，每项一句话、可验收的动作），"
            + "有已批准的执行计划就把计划各条落成项；每开始一项就把它改 doing、上一项改 done（同时只允许一项 doing）；"
            + "不再重试的标 failed，换个办法再试的保持 doing；全部做完再写一次，把每项都标成 done。"
            + "中途改了计划，也用本工具把清单整表更新成新计划。")
    public String writeTodo(
            @ToolParam(description = "完整清单（整表替换）；每项含 content 与 status") List<TodoItem> todos,
            ToolContext toolContext) {
        Object sid = toolContext == null ? null : toolContext.getContext().get(PresentArtifactTool.CTX_SESSION_ID);
        Object fn = toolContext == null ? null : toolContext.getContext().get(CTX_TODO);
        Object state = toolContext == null ? null
                : toolContext.getContext().get(com.wenqu.ai.agentx.SpringAiToolAdapter.CTX_AGENT_STATE);
        if (!(sid instanceof String sessionId) || sessionId.isBlank()){ return "错误：无法定位当前会话"; }
        if (!(fn instanceof WriteFn write)){ return "错误：本轮未启用任务清单"; }
        if (todos == null || todos.isEmpty()){ return "错误：清单为空。要收尾请把每一项显式标为 done 后整表传回。"; }
        return write.write(todos, state instanceof io.agentscope.core.state.AgentState s ? s : null);
    }

    /**
     * 校验并归一模型传来的清单（不抛异常：工具报错会让模型反复重试，这里能救的都救）。
     *
     * @return 归一后的条目 + 一句给用户看的说明（被截掉/被改掉的项）
     */
    public Normalized normalize(List<TodoItem> raw) {
        List<TodoItem> items = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        boolean doingTaken = false;
        for (TodoItem it : raw) {
            if (it == null){ continue; }
            String content = contentOf(it, notes);
            if (content == null){ continue; }
            String status = normalizeStatus(it, notes);
            if (status.equals("doing")) {
                if (doingTaken) {
                    notes.add("同时有多项标成进行中，已把靠后的降为待办（一次只做一件事）");
                    status = "pending";
                } else {
                    doingTaken = true;
                }
            }
            if (items.size() >= MAX_ITEMS) {
                notes.add("清单最多 " + MAX_ITEMS + " 项，多出的已丢弃（请合并步骤或分轮进行）");
                break;
            }
            items.add(new TodoItem(content, status));
        }
        if (items.isEmpty()){ notes.add("清单为空，未更新"); }
        return new Normalized(items, notes);
    }

    /** 条目内容：空白条目返回 null（整条跳过）；超长截断并记说明 */
    private static String contentOf(TodoItem it, List<String> notes) {
        String content = it.content() == null ? "" : it.content().strip();
        if (content.isEmpty()){ return null; }
        if (content.length() > MAX_ITEM_CHARS) {
            content = content.substring(0, MAX_ITEM_CHARS) + "…";
            notes.add("有条目过长，已截断（清单条目请写一句话）");
        }
        return content;
    }

    /** 状态归一：未知状态落回 pending 并记说明 */
    private static String normalizeStatus(TodoItem it, List<String> notes) {
        String status = it.status() == null ? "pending" : it.status().strip().toLowerCase();
        if (!status.equals("pending") && !status.equals("doing")
                && !status.equals("done") && !status.equals("failed")) {
            notes.add("状态「" + it.status() + "」不认识，按 pending 处理");
            return "pending";
        }
        return status;
    }

    /** 归一结果 */
    public record Normalized(List<TodoItem> items, List<String> notes) {
        public boolean ok() {
            return !items.isEmpty();
        }
    }

    /** 组装清单文档（同一份 JSON 既落库、也作 SSE 载荷与账本载荷，避免三处各拼一遍对不上号） */
    public String docJson(String turnId, List<TodoItem> items) {
        // 手工组装而不是直接序列化 record：fastjson 1.x 认不出 record 的访问式取值，
        // 整表会被序列化成 [{},{},{}]（实测：清单落库了但条目全空，右栏渲染成一片空白）
        List<Map<String, Object>> rows = new ArrayList<>(items.size());
        for (TodoItem i : items) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("content", i.content());
            row.put("status", i.status());
            rows.add(row);
        }
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("turnId", turnId);
        doc.put("items", rows);
        doc.put("updatedAt", LocalDateTime.now().withNano(0).toString());
        return com.alibaba.fastjson.JSON.toJSONString(doc);
    }

    /** 整表覆盖落库 */
    public void save(String sessionId, String doc) {
        sessionService.saveTodos(sessionId, doc);
    }

    /** 回给模型的文本：清单快照 + 被归一/截断的说明 + 下一步该怎么维护 */
    public String describe(Normalized n) {
        long done = n.items().stream().filter(i -> i.status().equals("done")).count();
        long doing = n.items().stream().filter(i -> i.status().equals("doing")).count();
        long failed = n.items().stream().filter(i -> i.status().equals("failed")).count();
        StringBuilder sb = new StringBuilder();
        sb.append("任务清单已更新（共 ").append(n.items().size()).append(" 项：完成 ")
                .append(done).append("、进行中 ").append(doing);
        if (failed > 0){ sb.append("、失败 ").append(failed); }
        sb.append("、待办 ")
                .append(n.items().size() - done - doing - failed).append("）。\n");
        for (TodoItem i : n.items()) {
            String mark = i.status().equals("done") ? "- [x] "
                    : i.status().equals("doing") ? "- [>] "
                    : i.status().equals("failed") ? "- [!] " : "- [ ] ";
            sb.append(mark).append(i.content()).append('\n');
        }
        if (!n.notes().isEmpty()) {
            sb.append("注意：").append(String.join("；", n.notes())).append('\n');
        }
        sb.append("请继续推进；开始下一项时把它改成 doing、上一项改成 done，全部完成后把每项都标成 done。");
        return sb.toString();
    }
}
