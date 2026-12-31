package com.wenqu.ai.service.chat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.engine.RunEventType;
import lombok.extern.slf4j.Slf4j;

/**
 * 收集型 SSE 通道：把问答流水线发出的事件收进内存，而不是写给浏览器。
 * <p>
 * 用途：**没有客户端**却需要跑一次完整问答的场景（当前是定时执行智能体）。复用的是同一条
 * {@link ChatService#chat} 流水线，因此检索、引用来源、配图、产物交付、深度思考、工具调用、
 * 子代理编排的行为与网页问答**完全一致**——而不是另写一条"简化版问答"再慢慢补齐差异。
 * <p>
 * 实现：继承 {@link SseEmitter} 并重写 {@code send(SseEventBuilder)}，把事件帧收进列表且
 * **不调用 super**（因此不需要已初始化的 HTTP response）。调用方只需要：
 * <ul>
 *   <li>{@link #awaitDone(long)} 等到 {@code done} / {@code error} 事件或超时；</li>
 *   <li>{@link #answer()} 取拼接好的回答正文；{@link #lastError()} 取错误文案。</li>
 * </ul>
 * ⚠️ 这里解析的是**自家协议**（事件名 + data 里的 JSON）：事件名见 ChatService 的
 * {@code sendSseEvent} 调用（正文 {@code token}、完成 {@code done}、错误 {@code error}），
 * 改名要同步本类与前端 {@code api.js} 的事件分发。
 * <p>
 * 另外：本类不参与"客户端断开"语义——{@code ACTIVE_SSE} 的断开标记永远不会被打上，
 * 所以定时任务不会被误判为断开。用完后由 {@link ChatService#forgetSseChannel} 主动清登记。
 *
 * @author yuanke
 */
@Slf4j
public class CollectingSseEmitter extends SseEmitter {

    /** 运行视角转发白名单：分支关键帧上翻父轮（token/thinking/正文增量不在此列）。 */
    private static final java.util.Set<String> FORWARDED_TYPES = java.util.Set.of(
            RunEventType.TOOL_STATUS.sseName(), RunEventType.TOOL_OUTPUT.sseName(),
            RunEventType.APPROVAL_REQUIRED.sseName(), RunEventType.RETRIEVED.sseName(),
            RunEventType.ARTIFACT.sseName(), RunEventType.WARN.sseName(),
            RunEventType.ASK_USER.sseName());

    /** 原始事件帧（保留 SSE 文本，便于排查"定时任务为何没输出"） */
    private final List<String> frames = Collections.synchronizedList(new ArrayList<>());
    private final StringBuilder answer = new StringBuilder();
    private final StringBuilder thinking = new StringBuilder();
    /** 等到 done 或 error 时归零 */
    private final CountDownLatch settled = new CountDownLatch(1);
    private volatile String lastError;
    private volatile String donePayload;
    private volatile boolean finished;
    private final CopyOnWriteArrayList<Runnable> settledListeners = new CopyOnWriteArrayList<>();
    /**
     * 过程事件的转发口（分支实时下钻）：分支那一轮没有浏览器通道，但它正在跑哪一步
     * 是父轮卡片上唯一看不见的东西。登记后每帧过程事件（tool_status / tool_output）
     * 原样转给父轮通道一次，父轮侧只改事件名、不改内容——不在此处重新组装一份协议。
     */
    private volatile java.util.function.BiConsumer<String, String> forwarder;
    /**
     * 正文增量转发口（OpenAI 兼容端点的真流式）：每收到一帧 {@code token} 就把增量交出去。
     * 只转发正文，不转发 thinking/tool 过程——外部客户端拿到的 content 必须是最终答案本身。
     */
    private volatile java.util.function.Consumer<String> tokenForwarder;
    /**
     * 全帧转发口（A 期 run 投影用）：每收到一帧就交出 (事件名, 原始 SSE 文本)。
     * <p>与上面两个定向转发口不同，它不挑事件，投影层自己按契约白名单过滤——native 新增事件
     * 不必回来改这个类。默认 null，定时任务 / MCP / 子智能体分支行为逐字节不变。
     */
    private volatile java.util.function.BiConsumer<String, String> allFrameForwarder;

    public CollectingSseEmitter() {
        super(0L);   // 不设 SSE 超时：节奏由调用方的 awaitDone 控制
    }

    @Override
    public void send(SseEventBuilder builder) {
        StringBuilder raw = new StringBuilder();
        for (ResponseBodyEmitter.DataWithMediaType part : builder.build()) {
            Object data = part.getData();
            if (data instanceof String s){ raw.append(s); }
        }
        String text = raw.toString();
        frames.add(text);
        consume(text);
    }

    /** 登记过程事件转发口（由父轮的执行器调用；null=不转发，定时任务那条通路就是这个状态） */
    public void forwardProcess(java.util.function.BiConsumer<String, String> listener) {
        this.forwarder = listener;
    }

    /** 登记正文增量转发口（OpenAI 兼容端点真流式用；null=不转发） */
    public void forwardTokens(java.util.function.Consumer<String> listener) {
        this.tokenForwarder = listener;
    }

    /** 登记全帧转发口（A 期 run 投影；null=不转发） */
    public void forwardAllFrames(java.util.function.BiConsumer<String, String> listener) {
        this.allFrameForwarder = listener;
    }

    /**
     * 父轮不再等待（停止或超时）：让 {@link #awaitDone} 立即返回，分支执行器据此收尾。
     * <p>只负责解除等待，真正叫停子轮由分支执行器调 {@code RunLiveControl.stopTurn}。
     */
    public void cancel(String reason) {
        if (lastError == null || lastError.isBlank()){ lastError = reason == null ? "父轮已结束" : reason; }
        settle();
    }

    /** 解析一帧：event 名 + data 里的 {type,content,...} */
    private void consume(String raw) {
        try {
            int at = raw.indexOf("data:");
            if (at < 0){ return; }
            JSONObject o = JSON.parseObject(raw.substring(at + 5).trim());
            if (o == null){ return; }
            String type = o.getString("type");
            if (type == null){ return; }
            // 旁路转发：投影失败不能掐断用户正在跑的这轮问答。单独 catch 并留痕，
            // 不是把错误吞掉——投影层自己会把异常写进 run.error 让集成方看得见。
            java.util.function.BiConsumer<String, String> all = allFrameForwarder;
            if (all != null) {
                try {
                    all.accept(type, raw);
                } catch (Exception e) {
                    log.warn("[COLLECT] 全帧投影失败 type={}: {}", type, e.getMessage());
                }
            }
            if (RunEventType.TOKEN.sseName().equals(type)) {
                String c = nullToEmpty(o.getString("content"));
                answer.append(c);
                java.util.function.Consumer<String> f = tokenForwarder;
                if (f != null) {
                    try {
                        f.accept(c);
                    } catch (Exception ignored) {
                        // 客户端已断开：本轮仍按后台续跑/落库口径收尾
                    }
                }
            } else if (RunEventType.THINKING.sseName().equals(type)) {
                thinking.append(nullToEmpty(o.getString("content")));
            } else if (RunEventType.ERROR.sseName().equals(type)) {
                lastError = nullToEmpty(o.getString("content"));
                settle();
            } else if (RunEventType.DONE.sseName().equals(type)) {
                Object c = o.get("content");
                donePayload = c == null ? null : JSON.toJSONString(c);
                settle();
            } else if (FORWARDED_TYPES.contains(type)) {
                java.util.function.BiConsumer<String, String> f = forwarder;
                if (f != null) {
                    try {
                        f.accept(type, o.getString("content"));
                    } catch (Exception ignored) {
                        // 转发失败不影响分支自己那一轮（父轮通道可能已被观众关掉）
                    }
                }
            }
        } catch (Exception e) {
            // 单帧解析失败不影响整轮执行（帧本身已保留）
            log.debug("[SCHEDULED] 事件帧解析失败: {}", e.getMessage());
        }
    }

    private void settle() {
        boolean fire = false;
        synchronized (this) {
            if (!finished) {
                finished = true;
                settled.countDown();
                fire = true;
            }
        }
        if (fire) {
            for (Runnable cb : settledListeners) {
                try {
                    cb.run();
                } catch (Exception e) {
                    log.warn("[SCHEDULED] 收集通道收尾回调失败: {}", e.toString());
                }
            }
            settledListeners.clear();
        }
    }

    /** 非阻塞收尾回调：done/error/cancel 任一时刻到达后执行一次（已完成则立即执行）。 */
    public void onSettled(Runnable callback) {
        if (callback == null) {
            return;
        }
        boolean runNow = false;
        synchronized (this) {
            if (finished) {
                runNow = true;
            } else {
                settledListeners.add(callback);
            }
        }
        if (runNow) {
            callback.run();
        }
    }

    /** 等待本轮结束（done / error）；返回 false = 超时（调用方按"可能仍在跑"处理） */
    public boolean awaitDone(long timeoutMs) {
        try {
            return settled.await(Math.max(1, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** 拼接好的回答正文（token 事件累积） */
    public String answer() {
        return answer.toString();
    }

    /** 思维链（thinking 事件累积；定时任务一般不用，留作排查） */
    public String thinking() {
        return thinking.toString();
    }

    /** error 事件的文案；无错为 null */
    public String lastError() {
        return lastError;
    }

    /** done 事件里的 content（含会话/消息/引用等汇总 JSON 文本）；未收到为 null */
    public String donePayload() {
        return donePayload;
    }

    /** 事件帧原文（排查用） */
    public List<String> frames() {
        return List.copyOf(frames);
    }

    /** 已完成（收到 done 或 error） */
    public boolean isSettled() {
        return finished;
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
