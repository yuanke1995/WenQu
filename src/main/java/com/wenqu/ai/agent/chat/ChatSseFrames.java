package com.wenqu.ai.agent.chat;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.engine.RunEventType;
import lombok.extern.slf4j.Slf4j;

/**
 * SSE 原始帧发送与序列化、通道断开标记、事件账本类型筛选与载荷整形，以及整轮心跳/看门狗调度。
 * <p>进账本的事件名由 RunEventType 单点声明，这里不再手抄一份。
 */
@Slf4j
final class ChatSseFrames {

    private ChatSseFrames() {
    }

    private static final Set<String> LEDGER_SSE_TYPES = RunEventType.sseLedgerNames();

    /** 工具终态帧的 SSE 类型；落账本时统一记成 {@code tool}，前端不必认识两个名字。 */
    private static final String TOOL_STATUS_SSE_TYPE = RunEventType.TOOL_STATUS.sseName();

    /** 一条待落账本的记录：账本类型 + 载荷。 */
    record Row(String type, String payload) {
    }

    /**
     * 把一帧解析成账本行；返回 null 表示这一帧不该入账（非结构性事件、start/preparing，或载荷不可解析）。
     */
    static Row resolveLedgerRow(String type, String content) {
        boolean toolLedger = TOOL_STATUS_SSE_TYPE.equals(type);
        if (!LEDGER_SSE_TYPES.contains(type) && !toolLedger) {
            return null;
        }
        String ledgerType = toolLedger ? "tool" : type;
        String ledgerPayload = toolLedger ? toolLedgerPayload(content) : content;
        return ledgerPayload == null ? null : new Row(ledgerType, ledgerPayload);
    }

    /**
     * 工具终态 → 账本摘要。只保留「这一步是谁、成没成、多久、第几步」，
     * 入参与输出各截一段：账本服务事后回看，不承担原文复读（原文在消息表/工具卡里）。
     * <p>返回 null 表示这一帧不该入账（start/preparing，或载荷不可解析）。
     */
    private static String toolLedgerPayload(String content) {
        if (content == null || content.isBlank()){ return null; }
        try {
            JSONObject o = JSON.parseObject(content);
            String status = o.getString("status");
            if (status == null || "start".equals(status)
                    || Boolean.TRUE.equals(o.getBoolean("preparing"))) {
                return null;
            }
            JSONObject out = new JSONObject();
            for (String k : new String[]{"name", "label", "hint", "status", "elapsedMs",
                    "stepId", "startedAtMs", "waitedMs"}) {
                Object v = o.get(k);
                if (v != null){ out.put(k, v); }
            }
            // 入参只在够短时整份带走：截断后的半截 JSON 前端解析不了，参数摘要反而消失。
            // 长入参的完整原文在消息表的工具卡里，账本不重复存。
            String args = o.getString("args");
            if (args != null && !args.isBlank() && args.length() <= 200){ out.put("args", args); }
            String result = o.getString("result");
            if (result != null && !result.isBlank()){ out.put("result", clipForLedger(result, 240)); }
            return out.toJSONString();
        } catch (Exception e) {
            // 载荷不是 JSON（历史行或被截断）：宁可不记这一行，也不往账本写半截垃圾
            log.debug("[LEDGER] tool_status 载荷解析失败，跳过: {}", e.getMessage());
            return null;
        }
    }

    private static String clipForLedger(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    static String toJson(Object value) {
        return JSON.toJSONString(value);
    }

    /**
     * 组装一帧 SSE 的 JSON 正文（type/content/sessionId 一律走 JSON 序列化，避免手工拼接漏转义）。
     * {@code seq} 为 null 时不带序号字段。
     */
    static String frameBody(String type, String content, String sessionId, Long seq) {
        JSONObject o = new JSONObject();
        o.put("type", type);
        o.put("content", content == null ? "" : content);
        o.put("sessionId", sessionId == null ? "" : sessionId);
        if (seq != null){ o.put("seq", seq); }
        return o.toJSONString();
    }

    /** 直发一帧（事件总线外的通道）：失败只打标记日志，不抛错。 */
    static boolean sendDirect(SseEmitter emitter, String type, String content, String sessionId) {
        try {
            emitter.send(SseEmitter.event()
                    .name(type)
                    .data(frameBody(type, content, sessionId, null)));
            return true;
        } catch (IOException e) {
            markDead(emitter);
            log.warn("[FAIL-LOUD] SSE 客户端断开 (type={}, session={}): {}", type, sessionId, e.getMessage());
            return false;
        } catch (IllegalStateException e) {
            // "ResponseBodyEmitter has already completed"：终态/截断之后仍有发送（如迟到的流增量）。
            // 必须在这里咽掉——异常冒出会走 DispatcherServlet 的异步派发错误分支，
            // 全局异常处理器再往 text/event-stream 里写 ResultJson，必然二次失败并刷屏。
            markDead(emitter);
            log.debug("[SSE] 通道已关闭，事件丢弃 (type={}, session={}): {}", type, sessionId, e.getMessage());
            return false;
        }
    }

    static boolean sendFrame(SseEmitter emitter, String type, String content, String sessionId, Object seq) {
        try {
            Long seqNum = seq instanceof Number n ? n.longValue() : null;
            emitter.send(SseEmitter.event().name(type)
                    .data(frameBody(type, content, sessionId, seqNum)));
            return true;
        } catch (Exception e) {
            log.debug("[RUN] 接流首帧发送失败（观众可能又走了）: session={} {}", sessionId, e.getMessage());
            return false;
        }
    }

    /** 活跃 SSE 通道的断开标记（emitter → 已断开）。 */
    private static final ConcurrentHashMap<SseEmitter, AtomicBoolean> ACTIVE_SSE = new ConcurrentHashMap<>();

    static void track(SseEmitter emitter) {
        ACTIVE_SSE.put(emitter, new AtomicBoolean());
    }

    static boolean isDead(SseEmitter emitter) {
        AtomicBoolean dead = ACTIVE_SSE.get(emitter);
        return dead != null && dead.get();
    }

    static void markDead(SseEmitter emitter) {
        // 只给还登记着的通道打标：条目已被完成回调移除的 emitter（终态之后迟到的一次发送失败）
        // 不能再插回去——插回去就再没有回调会移除它，静态表从此慢性漏水。没登记 = 它的断开状态
        // 已经没有读者（互斥拒绝那条短命通道同理，本来就没注册过生命周期回调）。
        AtomicBoolean flag = ACTIVE_SSE.get(emitter);
        if (flag != null){ flag.set(true); }
    }

    static void remove(SseEmitter emitter) {
        ACTIVE_SSE.remove(emitter);
    }

    /**
     * 被「断线宽限到点」掐掉的轮次登记（sessionId → turnId）。
     */
    private static final ConcurrentHashMap<String, String> BARE_ABORTS = new ConcurrentHashMap<>();

    /**
     * 被用户叫停的轮次登记（sessionId → turnId）：与 BARE_ABORTS 同一套桥接的另一条腿。
     */
    private static final ConcurrentHashMap<String, String> STOP_MARKS = new ConcurrentHashMap<>();

    /** 本轮发给用户的那一句失败原因（emitter → 归属与原文），随收尾落到消息行。 */
    record TurnError(String sessionId, String turnId, String text) {
    }

    private static final ConcurrentHashMap<SseEmitter, TurnError> TURN_ERRORS = new ConcurrentHashMap<>();

    static void addBareAbort(String sessionId, String turnId) {
        BARE_ABORTS.put(sessionId, turnId);
    }

    static boolean takeBareAbort(String sessionId, String turnId) {
        return BARE_ABORTS.remove(sessionId, turnId);
    }

    static void addStopMark(String sessionId, String turnId) {
        STOP_MARKS.put(sessionId, turnId);
    }

    static boolean takeStopMark(String sessionId, String turnId) {
        return turnId != null && turnId.equals(STOP_MARKS.remove(sessionId));
    }

    static void putError(SseEmitter emitter, String sessionId, String turnId, String text) {
        TURN_ERRORS.put(emitter, new TurnError(sessionId, turnId, text));
    }

    static boolean saveError(SseEmitter emitter, com.wenqu.ai.service.session.SessionService sessionService) {
        TurnError err = emitter == null ? null : TURN_ERRORS.remove(emitter);
        if (err == null || err.sessionId() == null){ return false; }
        sessionService.saveTurnFailure(err.sessionId(), err.turnId(), err.text());
        return true;
    }

    /** 心跳间隔 15s：小于常见中间代理 60s 读超时与前端 120s 空闲看门狗，留足余量。 */
    private static final long TOOL_HEARTBEAT_INTERVAL_MS = 15_000;

    /**
     * 提前收轮（用户点停止 / 看门狗判预算用尽）后留给引擎发 done 的宽限期。
     * <p>done 是终态事实的唯一载体（finalContent/blocks/notice/messageId/tokens），抢先 complete 让客户端
     * 只收到那句 warn、拿不到 done，
     * 界面只能落回本地抄的那句「已停止生成」文案，blocks/工具卡要等刷新才看得见。
     * <p>引擎收口时自己会关流，这里的定时器只兜「引擎再也走不到收口」的那种；之所以取 90s 而不是几秒：
     * 中断是协作式的，在途那一次模型调用要跑完（模型静默上限由 chat.modelStallTimeoutMs 管），
     * 3s 宽限期在预算支路上根本等不到 done。
     */
    private static final long STOP_CLOSE_GRACE_MS = 90_000L;

    /** 停止兜底关流的单线程池：与心跳/看门狗分池，慢客户端的 send 不能拖住这里。 */
    private static final ScheduledExecutorService STOP_CLOSE_POOL =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "sse-stop-close");
                t.setDaemon(true);
                return t;
            });

    /** SSE 心跳调度池（2 线程，守护）：仅供 15s keepalive 注释行下发。与看门狗分池——心跳是
     *  高频周期任务（百级并发 = 每 15s 约两百次 send），看门狗是整轮截断的安全网：同队时一个
     *  慢客户端卡住的 send 会连看门狗一起停摆，全平台的截断机制失效 */
    private static final ScheduledExecutorService TOOL_HEARTBEAT_POOL =
            Executors.newScheduledThreadPool(2, r -> {
                Thread t = new Thread(r, "sse-keepalive");
                t.setDaemon(true);
                return t;
            });

    /** 整轮存活看门狗（独立单线程，与心跳分池见上）：检查本身无 IO。到点的截断收尾虽有阻塞
     *  send，但失联客户端快速抛错、健康客户端 send 极短，独占线程不与两百次/15s 的心跳互相放大 */
    private static final ScheduledExecutorService TURN_WATCHDOG_POOL =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "turn-watchdog");
                t.setDaemon(true);
                return t;
            });

    /** 提前收轮的那几条支路共用的兜底关流：到点仍没被引擎关掉才关，重复 complete 是无害的。 */
    static void scheduleClose(ChatRunRuntime runtime, SseEmitter emitter) {
        if (emitter == null){ return; }
        STOP_CLOSE_POOL.schedule(() -> runtime.completeEmitter(emitter),
                STOP_CLOSE_GRACE_MS, TimeUnit.MILLISECONDS);
    }

    /**
     * 按 15s 间隔向 emitter 发 SSE 注释行（":keepalive"）保活，返回句柄供停止/移交。
     * 发送失败（客户端已断开）自停，防任务泄漏。供 startRunHeartbeat 与 runChat 前置阶段共用。
     */
    static ScheduledFuture<?> scheduleKeepalive(SseEmitter emitter, String phase) {
        AtomicReference<ScheduledFuture<?>> self = new AtomicReference<>();
        ScheduledFuture<?> f = TOOL_HEARTBEAT_POOL.scheduleWithFixedDelay(() -> {
            try {
                emitter.send(SseEmitter.event().comment("keepalive"));
            } catch (Exception e) {
                log.debug("[RUN-HEARTBEAT] {}心跳下发失败（客户端可能已断开），心跳自停: {}", phase, e.getMessage());
                ScheduledFuture<?> s = self.get();
                if (s != null){ s.cancel(false); }
            }
        }, TOOL_HEARTBEAT_INTERVAL_MS, TOOL_HEARTBEAT_INTERVAL_MS, TimeUnit.MILLISECONDS);
        self.set(f);
        return f;
    }

    /**
     * 整轮存活看门狗：每 {@link #TOOL_HEARTBEAT_INTERVAL_MS} 检查一次「墙钟 − 人工等待」是否越过预算。
     * 到点先发 warn（此刻 emitter 还活着，前端气泡真能看到那句「已到整轮时间上限」），再 dispose 停流
     * （半程正文按截断态落库），连接留给引擎收口发完 done 再关（见 {@link #scheduleClose}）。
     * 失联兜底另有 15s 心跳、前端 120s 空闲看门狗与各阶段自身超时，本看门狗只管「整轮做机器工作太久」。
     * <p>每个 tick 先认一次「这一轮还是不是我登记的那一轮」（见 {@link TurnDeadline#turnId}）：
     * 台账刻意比通道活得久，一旦越不过本轮终态就再没有停它的地方。
     * 预算是给正在干活的轮设的天花板，不是给历史轮开的闹钟。
     */
    static ScheduledFuture<?> startWatchdog(ChatRunRuntime runtime, SseEmitter emitter, String sessionId,
                                            TurnDeadline d) {
        ScheduledFuture<?> f = TURN_WATCHDOG_POOL.scheduleWithFixedDelay(() -> {
            TurnHandle now = sessionId == null ? null : TurnRegistry.handle(sessionId);
            if (now == null || (d.turnId != null && !d.turnId.equals(now.turnId()))) {
                TurnRegistry.stopDeadline(emitter);   // 本轮已收口（或已被新一轮顶替）：看门狗到此为止
                return;
            }
            long machineMs = d.machineMs();
            if (machineMs <= d.budgetMs){ return; }
            if (!d.fired.compareAndSet(false, true)){ return; }
            log.warn("[FAIL-LOUD] 本轮问答超时截断: session={} 机器耗时 {}ms / 预算 {}ms（人工等待 {}ms 不计入）",
                    sessionId, machineMs, d.budgetMs, d.humanWaitMs.get());
            try {
                runtime.sendSseEvent(emitter, RunEventType.WARN.sseName(), TurnRecorder.TURN_BUDGET_NOTE, sessionId);
                // 与用户点停止同一条口径：warn 先到，done 由引擎收口那一侧发（半程正文/blocks/notice
                // 都在 done 上），这里只排兜底关流。当场 complete 的后果是客户端只有一句 warn、
                // 半个终态都没有。
                scheduleClose(runtime, emitter);
            } finally {
                TurnRegistry.stopDeadline(emitter);
            }
        }, TOOL_HEARTBEAT_INTERVAL_MS, TOOL_HEARTBEAT_INTERVAL_MS, TimeUnit.MILLISECONDS);
        d.watchdog = f;
        return f;
    }
}
