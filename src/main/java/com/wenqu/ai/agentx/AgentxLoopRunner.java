package com.wenqu.ai.agentx;

import com.wenqu.ai.agentx.turn.TurnFollowLoop;
import com.wenqu.ai.service.model.ModelRegistryService;
import com.wenqu.ai.service.goal.GoalService;
import lombok.RequiredArgsConstructor;

/**
 * 跟随循环的驱动（从 AgentxFollowRunner 抽出）：建协调器与循环、装状态镜像、跑循环、
 * 收口人工等待、把事件游标推到 head。
 *
 * <p>读取起点与播报起点分开定：读取起点是「本轮第一条事件」（续跑那一跑里批准之前跑掉的工具
 * 也属于这一轮，从接回时刻起读会让落库的工具卡只剩半截）；播报起点是接回/开轮那一刻，
 * 历史帧不重放给观众。
 *
 * <p>待办挂起（{@code SUSPEND}）与唤醒复用（{@link #resume}）共用同一套循环状态：挂起时循环对象、
 * 游标、已播报待办集合都留在 {@link AgentxFollowCtx} 里，线程退出但不结算。
 *
 * @author yuanke
 */
@RequiredArgsConstructor
public class AgentxLoopRunner {

    private static final long STATE_RECHECK_MS = 10_000L;
    private static final long LAUNCH_GRACE_MS = 30_000L;

    private final FrameworkSessions sessions;
    private final WenquAgentxTools tools;
    private final GoalService goalService;
    private final AgentxTurnUsage turnUsage;
    private final AgentxPendingAnnouncer pendingAnnouncer;
    private final AgentxTurnSnapshot turnSnapshotBuilder;
    private final AgentxLogDrain logDrain;

    /** 首次开轮：初始化本轮上下文并跑跟随循环。 */
    public void run(AgentxFollowCtx c, ModelRegistryService.ModelRoute route, long startCursor) {
        c.route = route;
        initContext(c, route, startCursor, false);
        loop(c);
    }

    /** 挂起轮唤醒：复用原有上下文（循环对象/游标/录制器）继续跟，从当前游标续读。 */
    public void resume(AgentxFollowCtx c) {
        if (c.suspendedAt > 0) {
            c.humanWaitMs += Math.max(0L, System.currentTimeMillis() - c.suspendedAt);
            c.suspendedAt = 0;
        }
        initContext(c, c.route, 0L, true);
        loop(c);
    }

    private void initContext(AgentxFollowCtx c, ModelRegistryService.ModelRoute route, long startCursor,
                             boolean resuming) {
        // 恢复轮只对用户轮生效：目标轮的收尾由 GoalService 记账，多落一条「重启中断」的助手行会跟目标状态打架
        c.orphanRecovered = c.recovered && (c.turnId == null || !c.turnId.startsWith("goal:"));
        if (!resuming) {
            // 断流对账的读数起点：主链模型包装器按会话常驻、跨轮复用，本轮的断流次数只能取收尾读数
            // 减开轮读数（见 MeteredModel.abruptCloses）。实例还没建出来时是 null——那一跑连模型都没调，
            // 也就没有「断流」可判。
            c.turnModel = sessions.chatModel(sessions.key(c.cmd));
            c.abruptBefore = c.turnModel == null ? 0L : c.turnModel.abruptCloses();
            c.modelErrBefore = c.turnModel == null ? 0L : c.turnModel.modelErrors();
        }
        // 接流快照改由本轮自己供：外壳开轮时只有「还没出字」那份空快照，而正文/工具卡/时间线
        // 只活在这里的 AgentxTurnRecording 与引用池里。不回填的表现为——生成中刷新，气泡接回来是一片空白。
        c.channel.offerSnapshot(() -> turnSnapshotBuilder.build(c, route));
        if (!resuming) {
            // 读取起点与播报起点分开定：
            //  - 读取起点是「本轮第一条事件」——续跑那一跑里批准之前跑掉的工具也属于这一轮，
            //    从接回时刻起读会让落库的工具卡只剩半截；
            //  - 播报起点是接回/开轮那一刻，历史帧不重放给观众（前端按 pos 去重只护得住同一条气泡，
            //    跨轮重放等于把上一轮的正文再打一遍）。
            c.loop = new TurnFollowLoop();
            c.loop.seed(AgentxTextUtil.turnStartSeq(c.session,
                    c.current == null ? null : c.current.turnId(), startCursor), startCursor);
            c.mirror = new AgentxTurnMirror();
        }
        // 会话状态跟事件认（见 AgentxTurnMirror）。起轮/唤醒都先按权威待办重种一次：
        // 唤醒时应以框架此刻的 pending 为准（刚答掉的卡已不在里面）。
        c.mirror.resyncPending(c.session);
    }

    private void loop(AgentxFollowCtx c) {
        ModelRegistryService.ModelRoute route = c.route;
        // 连续多步没有带回新信息：由引擎叫停（不再等模型自己停下来）
        // 等待预算用尽：卡片已落终态，收尾时不再对用户说「答完会自动接着跑」
        // 本轮有没有真的被框架启动。投递循环 100ms 一跳，正常几百毫秒内就离队；被闸门跳过时它会
        // 永远停在 queued，而「没启动」这件事框架自己不报错——不另设一条早于整轮预算的判据，
        // 用户看到的就只是「转了五分钟然后说超时」，一个字也没有。
        long launchDeadline = c.startedAt + LAUNCH_GRACE_MS;
        // 兜底复查时刻：租约过期与 inbox 拒绝不落事件，只能按 STATE_RECHECK_MS 回查权威值

        // 一整轮里待办可能出好几次：批准之后模型仍可再要一次确认。所以这里不是「等一次答复」，
        // 而是跟随会话现状——有待办就挂起等人，没待办就跟到最后一条任务，任务结算了还要再看一眼
        // 有没有新待办或接续出来的新任务，两者都没有才算这一轮跑完；只等一次就收尾的话，
        // 第二次确认的卡发不出去，正文也是空的。
        TurnFollowLoop.Hooks followHooks = new AgentxFollowHooks(c.session, c.cmd, c.channel, c.pool, c.turnId,
                c.historyBefore, c.contextWindow, c.recording, c.loop, c.mirror,
                turnUsage, pendingAnnouncer, logDrain, sessions, tools, goalService);
        TurnFollowLoop.LoopResult loopResult = c.loop.run(new TurnFollowLoop.RunContext(
                c.current, launchDeadline, STATE_RECHECK_MS), followHooks);
        c.current = loopResult.current();
        if (c.loop.suspended()) {
            // 挂起：记下等待起点（唤醒后累加到人工等待统计），线程马上归还
            c.suspendedAt = System.currentTimeMillis();
            return;
        }
        // 收尾把游标跑到 head：这一轮的尾巴增量不能再漏（镜像传 null——出轮之后没人读状态）
        logDrain.drain(new AgentxLogDrain.DrainSpec(
                c.session, c.loop.cursor(), c.loop.emitFrom(), c.turnId, c.channel, c.recording, null));
    }
}
