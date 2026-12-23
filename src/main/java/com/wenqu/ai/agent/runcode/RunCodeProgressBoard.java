package com.wenqu.ai.agent.runcode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.engine.RunEventType;
import com.wenqu.ai.service.chat.ChatRunBus;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.sandbox.SandboxTools;
import lombok.extern.slf4j.Slf4j;

/**
 * run_code 实时面板的刷新与下发。
 */
@Slf4j
class RunCodeProgressBoard {

    /** 脚本子调用清单最多带这么多行进卡片（再多只报总数——清单本身不该比结果还长） */
    private static final int SUB_CALL_CARD_ROWS = 40;

    /** 交付类子调用的工具名（扇出清单里数它，卡片才写得出"这段脚本交回了几个文件"） */
    private static final String DELIVER_TOOL_NAME = "deliver_artifact";

    /**
     * run_code 实时面板的下发线程。与心跳/看门狗分池，理由与上面那条注释同源：
     * 一次慢客户端的 send 不许连坐别人的心跳。
     * <p><b>发送点刻意不在子调用线程上</b>：扇出六路时六个 Tomcat 线程同时往同一根 SSE 通道 send，
     * 各自的 HTTP 响应被自己刚发的进度帧卡住，脚本就停在第 7 次调用之前直到整段运行超时。
     * 子调用线程只置脏位，ticker 每秒最多合并成一帧。
     */
    private static final ScheduledExecutorService RUN_PROGRESS_POOL =
            Executors.newScheduledThreadPool(2, r -> {
                Thread t = new Thread(r, "runcode-progress");
                t.setDaemon(true);
                return t;
            });

    /** 面板刷新间隔：1s 一跳，与卡片上那份实时耗时同拍，扇出再密也不会把通道刷成洪水 */
    private static final long RUN_PROGRESS_INTERVAL_MS = 1000L;

    private final ConfigService configService;
    private final ChatRunBus chatRunBus;

    RunCodeProgressBoard(ConfigService configService, ChatRunBus chatRunBus) {
        this.configService = configService;
        this.chatRunBus = chatRunBus;
    }

    /**
     * 一次 run_code 起头：清掉上一段脚本的扇出清单与在途计数，并开一个每秒合并的下发 ticker。
     * <p>清单的作用域是<b>一次运行</b>：同一轮里连跑两段脚本时，第二张卡片不该显示第一段做过的事。
     * <p>刻意<b>不</b>复位 {@code subCallCount}：那是守卫按轮扣的预算，换一段脚本不会让额度回来，
     * 面板上把它如实标成「本轮额度」。
     */
    void start(RunCodeTurn turn) {
        turn.board().subCallLog.clear();
        turn.board().subCallRunning.clear();
        turn.board().subCallInFlight.set(0);
        turn.board().subCallDirty.set(true);
        turn.board().runBoardActive = true;
        stop(turn);
        AtomicReference<ScheduledFuture<?>> self = new AtomicReference<>();
        ScheduledFuture<?> f = RUN_PROGRESS_POOL.scheduleWithFixedDelay(() -> {
            try {
                if (!turn.board().runBoardActive) {
                    stop(turn);
                    return;
                }
                if (turn.board().subCallDirty.compareAndSet(true, false)) {
                    publishRunProgress(turn);
                }
            } catch (Exception e) {
                log.debug("[P3B] 进度帧生成失败（不影响脚本执行）: {}", e.getMessage());
            }
        }, RUN_PROGRESS_INTERVAL_MS, RUN_PROGRESS_INTERVAL_MS, TimeUnit.MILLISECONDS);
        self.set(f);
        turn.board().runProgress = f;
    }

    /** 停掉本段脚本的面板 ticker（终态、自停、整轮收尾三条路都走这里，句柄只有一份） */
    static void stop(RunCodeTurn turn) {
        ScheduledFuture<?> f = turn.board().runProgress;
        if (f != null) {
            f.cancel(false);
            turn.board().runProgress = null;
        }
    }

    /**
     * 组一份扇出清单（run_code 卡片的看板数据）。
     *
     * @param live 实时帧额外带上在途那几条（它们还没有结果可摘要），终态那份只给已完成的
     */
    Map<String, Object> buildFanOut(RunCodeTurn turn, boolean live) {
        List<Map<String, Object>> done = new ArrayList<>();
        int delivered = 0;
        synchronized (turn.board().subCallLog) {
            for (Map<String, Object> row : turn.board().subCallLog) {
                if (row == null) {
                    continue;
                }
                done.add(row);
                if (DELIVER_TOOL_NAME.equals(row.get("name")) && "done".equals(row.get("status"))) {
                    delivered++;
                }
            }
        }
        List<Map<String, Object>> items = new ArrayList<>(done.size() + turn.board().subCallRunning.size());
        items.addAll(done.size() > SUB_CALL_CARD_ROWS ? done.subList(0, SUB_CALL_CARD_ROWS) : done);
        if (live) {
            synchronized (turn.board().subCallRunning) {
                for (Map.Entry<String, Integer> e : turn.board().subCallRunning.entrySet()) {
                    int n = Math.max(1, e.getValue() == null ? 1 : e.getValue());
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("name", e.getKey());
                    row.put("status", "start");
                    row.put("running", n);
                    items.add(row);
                }
            }
        }
        Map<String, Object> fan = new LinkedHashMap<>();
        fan.put("total", done.size());
        fan.put("inFlight", Math.max(0, turn.board().subCallInFlight.get()));
        fan.put("items", items);
        if (done.size() > SUB_CALL_CARD_ROWS) {
            fan.put("omitted", done.size() - SUB_CALL_CARD_ROWS);
        }
        // 预算与并发上限：面板要能说出"这一次扇出离上限还有多远"，否则 12/50 和 12/12 看着一样
        fan.put("used", turn.board().subCallCount.get());
        fan.put("max", Math.max(1, configService.getInt("tool.runcode.maxSubCalls", 50)));
        fan.put("parallel", Math.max(1, ConfigDefaults.TOOL_RUNCODE_MAX_PARALLEL));
        if (delivered > 0) {
            fan.put("delivered", delivered);
        }
        return fan;
    }

    /**
     * 下发一帧脚本运行进度（实时面板）。
     * <p>只走实时通道：不进 {@code toolCalls}、不进账本——这份数据的价值在"当场看得见"，
     * 跑完后卡片自己带终态那份（随消息落库，刷新后仍点得开），两套真源只会对不上。
     */
    private void publishRunProgress(RunCodeTurn turn) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tool", SandboxTools.RUN_CODE_TOOL_NAME);
        payload.put("fanOut", buildFanOut(turn, true));
        String json = JSON.toJSONString(payload);
        boolean sent = false;
        try {
            sent = chatRunBus.publishRaw(turn.emitter(), RunEventType.RUNCODE_PROGRESS.sseName(), json,
                    turn.sessionId());
        } catch (Exception e) {
            log.debug("[P3B] 进度帧走总线失败，改直发: {}", e.getMessage());
        }
        if (sent) {
            return;
        }
        try {
            turn.emitter().send(SseEmitter.event().name(RunEventType.RUNCODE_PROGRESS.sseName())
                    .data(ChatRunBus.rawFrame(RunEventType.RUNCODE_PROGRESS.sseName(), json, turn.sessionId())));
        } catch (Exception e) {
            log.debug("[P3B] 进度帧下发失败（客户端可能已断开）: {}", e.getMessage());
        }
    }
}
