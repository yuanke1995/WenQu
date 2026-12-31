package com.wenqu.ai.agentx.turn;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import io.agentscope.core.session.SessionEvent;
import io.agentscope.harness.agent.session.AgentSession;

/**
 * 跟随循环的运行状态与退出决策：本轮怎么起、怎么停、是否空转/超时/从未启动，以及迭代游标与播报基准。
 * <p>循环体仍由引擎驱动；这里收口状态与“任务结算后还要不要继续跟”的决策。
 */
public final class TurnFollowLoop {

    private boolean stopped;
    private boolean stalled;
    private boolean timedOut;
    private boolean suspended;
    private boolean launched;
    private boolean neverLaunched;

    private long cursor;
    private long emitFrom;
    private int announcedRefs;
    private final Set<String> announcedApprovals = new LinkedHashSet<>();
    private final long[] usageStamp = {-1, -1};
    private long lastStateProbeAt;

    public void seed(long cursor, long emitFrom) {
        this.cursor = cursor;
        this.emitFrom = emitFrom;
    }

    public void launch() {
        launched = true;
    }

    public void stop() {
        stopped = true;
    }

    public void stall() {
        stalled = true;
    }

    public void timeout() {
        timedOut = true;
    }

    /** 因人在回路待办退出循环：线程归还，等裁决/停止事件唤醒后再进来。 */
    public void suspend() {
        suspended = true;
    }

    public boolean suspended() {
        return suspended;
    }

    public void markNeverLaunched() {
        neverLaunched = true;
    }

    public boolean stopped() {
        return stopped;
    }

    public boolean stalled() {
        return stalled;
    }

    public boolean timedOut() {
        return timedOut;
    }

    public boolean launched() {
        return launched;
    }

    public boolean neverLaunched() {
        return neverLaunched;
    }

    public long cursor() {
        return cursor;
    }

    public void cursor(long cursor) {
        this.cursor = cursor;
    }

    public long emitFrom() {
        return emitFrom;
    }

    public int announcedRefs() {
        return announcedRefs;
    }

    public void announcedRefs(int announcedRefs) {
        this.announcedRefs = announcedRefs;
    }

    public Set<String> announcedApprovals() {
        return announcedApprovals;
    }

    /** 流式用量帧的「上次 transcript 条数 + 上次发包墙钟」；数组原地更新。 */
    public long[] usageStamp() {
        return usageStamp;
    }

    public long lastStateProbeAt() {
        return lastStateProbeAt;
    }

    public void lastStateProbeAt(long lastStateProbeAt) {
        this.lastStateProbeAt = lastStateProbeAt;
    }

    /** 连续无进展的终止只对「这一跑还没结算」生效；恰好答完的那一轮应按正常轮收。 */
    public static boolean shouldStopForStall(boolean stalled, boolean settled) {
        return stalled && !settled;
    }

    /** 任务已结算后的复查钩子：drain、播报、放卡与任务读取仍由引擎提供。 */
    public interface SettledHooks {
        void pause(long millis);

        void drain();

        void emitRetrieved();

        Map<String, SessionEvent> pending();

        void announcePending(Map<String, SessionEvent> pending);

        AgentSession.Task latestTask(AgentSession.Task known);

        boolean mirrorHasPending();
    }

    public record SettledResult(boolean breakLoop, AgentSession.Task current) {
    }

    /** 主循环的外围依赖：所有 I/O 都从引擎注入，循环本身只负责顺序与状态。 */
    public interface Hooks {
        long now();

        void pause(long millis);

        long drain(long cursor, long emitFrom);

        boolean takePendingChanged();

        boolean takeTaskChanged();

        boolean takeMessageChanged();

        void emitLiveUsage(long[] usageStamp, boolean messageChanged);

        int emitRetrieved(int announcedRefs);

        boolean planSuperseded();

        void interrupt();

        void announcePending(Map<String, SessionEvent> pending);

        boolean stopRequested();

        void steerWrapUp();

        boolean takeWrapUp();

        boolean progressStalled();

        void warn(String text);

        void warnStall();

        boolean hasPending();

        /** 子智能体分支上挂着的待办（归集到本会话）：父轮同样挂起等人，不占线程空转。 */
        default boolean descendantPending() {
            return false;
        }

        Map<String, SessionEvent> pendingSnapshot();

        Map<String, SessionEvent> pending();

        AgentSession.Task latestTask(AgentSession.Task known);

        boolean activeRunsEmpty();
    }

    public record RunContext(AgentSession.Task current, long launchDeadline, long stateRecheckMs) {
    }

    public record LoopResult(AgentSession.Task current) {
    }

    /**
     * 跟随循环骨架：顺序与原 {@code followTurn} 的 while 体一致；所有 drain、发帧、落卡、
     * 会话查询都通过 {@link Hooks} 回到引擎，状态与退出判定留在这里。
     */
    public LoopResult run(RunContext ctx, Hooks hooks) {
        AgentSession.Task current = ctx.current();
        // 挂起唤醒会复用同一个循环对象：上一轮留下的 suspended 标记必须先清掉，
        // 否则本轮正常收尾/停止后仍会被 settleOrSuspend 判成「又挂起了」。
        suspended = false;
        while (true) {
            if (!launched && current != null && !"queued".equals(current.status())) {
                launch();
            }
            cursor = hooks.drain(cursor, emitFrom);
            FrameResult frame = runFrame(ctx, hooks, current);
            if (frame.decision() == Flow.BREAK) {
                break;
            }
            Flow pendingFlow = handlePending(ctx, hooks);
            if (pendingFlow == Flow.SUSPEND) {
                break;
            }
            if (pendingFlow == Flow.NEXT_CYCLE) {
                continue;
            }
            if (pendingFlow == Flow.BREAK) {
                break;
            }
            current = refreshTask(ctx, hooks, current, frame.taskChanged());
            if (current == null || current.settled()) {
                SettledResult settled = afterSettled(settledHooks(hooks), current);
                current = settled.current();
                if (settled.breakLoop()) {
                    break;
                }
                continue;
            }
            hooks.pause(200);
        }
        return new LoopResult(current);
    }

    private enum Flow {
        CONTINUE,
        NEXT_CYCLE,
        SUSPEND,
        BREAK
    }

    private record FrameResult(boolean taskChanged, Flow decision) {
    }

    private FrameResult runFrame(RunContext ctx, Hooks hooks, AgentSession.Task current) {
        boolean pendingChanged = hooks.takePendingChanged();
        boolean taskChanged = hooks.takeTaskChanged();
        hooks.emitLiveUsage(usageStamp, hooks.takeMessageChanged());
        announcedRefs = hooks.emitRetrieved(announcedRefs);
        if (hooks.planSuperseded()) {
            hooks.interrupt();
            return new FrameResult(taskChanged, Flow.BREAK);
        }
        if (pendingChanged) {
            hooks.announcePending(hooks.pendingSnapshot());
        }
        if (hooks.stopRequested()) {
            hooks.interrupt();
            stop();
            return new FrameResult(taskChanged, Flow.BREAK);
        }
        if ((current == null || !current.settled()) && hooks.takeWrapUp()) {
            hooks.steerWrapUp();
        }
        // 判据是「这一跑还没结算」：原实现用 current == null || !current.settled()，
        // 取反传进 shouldStopForStall 会让空转永远不停，只能靠机器预算兜底。
        if (shouldStopForStall(hooks.progressStalled(), current != null && current.settled())) {
            hooks.interrupt();
            stall();
            hooks.warnStall();
            return new FrameResult(taskChanged, Flow.BREAK);
        }
        if (!launched && current != null && hooks.now() > ctx.launchDeadline()
                && !hooks.hasPending() && hooks.activeRunsEmpty()) {
            markNeverLaunched();
            return new FrameResult(taskChanged, Flow.BREAK);
        }
        return new FrameResult(taskChanged, Flow.CONTINUE);
    }

    private Flow handlePending(RunContext ctx, Hooks hooks) {
        boolean own = hooks.hasPending();
        if (!own && !hooks.descendantPending()) {
            return Flow.CONTINUE;
        }
        if (own) {
            Map<String, SessionEvent> waiting = hooks.pendingSnapshot();
            if (!waiting.isEmpty()) {
                // 先确保卡片已落库并播报，再退出循环：线程归还给流水线，等待不再占用任何执行资源。
                // 后续由答复/停止事件经 Run 命令面唤醒，不再靠轮询与超时兜底。
                hooks.announcePending(waiting);
            }
        }
        suspend();
        return Flow.SUSPEND;
    }

    private AgentSession.Task refreshTask(RunContext ctx, Hooks hooks,
                                          AgentSession.Task current, boolean taskChanged) {
        if (taskChanged || hooks.now() - lastStateProbeAt >= ctx.stateRecheckMs()) {
            lastStateProbeAt = hooks.now();
            AgentSession.Task latest = hooks.latestTask(current);
            if (latest != null) {
                current = latest;
            }
        }
        return current;
    }

    private SettledHooks settledHooks(Hooks hooks) {
        return new SettledHooks() {
            @Override
            public void pause(long millis) {
                hooks.pause(millis);
            }

            @Override
            public void drain() {
                cursor = hooks.drain(cursor, emitFrom);
            }

            @Override
            public void emitRetrieved() {
                announcedRefs = hooks.emitRetrieved(announcedRefs);
            }

            @Override
            public Map<String, SessionEvent> pending() {
                return hooks.pending();
            }

            @Override
            public void announcePending(Map<String, SessionEvent> pending) {
                hooks.announcePending(pending);
            }

            @Override
            public AgentSession.Task latestTask(AgentSession.Task known) {
                return hooks.latestTask(known);
            }

            @Override
            public boolean mirrorHasPending() {
                return hooks.hasPending();
            }
        };
    }

    /**
     * 任务判结算后的最后一拍：先让出一拍补读迟到待办；有卡就继续跟，有新任务就切过去；
     * 都没有再补读一次，镜像仍有卡则继续，否则退出。顺序与引擎原实现一致。
     */
    public SettledResult afterSettled(SettledHooks hooks, AgentSession.Task current) {
        hooks.pause(150);
        hooks.drain();
        hooks.emitRetrieved();
        Map<String, SessionEvent> latePending = hooks.pending();
        if (!latePending.isEmpty()) {
            hooks.announcePending(latePending);
            return new SettledResult(false, current);
        }
        AgentSession.Task newer = hooks.latestTask(current);
        if (newer != null && !newer.settled()) {
            return new SettledResult(false, newer);
        }
        if (newer != null){ current = newer; }
        // 迟到的待办：任务判「结算」与待办出现之间没有原子边界，只复查一次会漏。
        // 这一次改走增量 drain + 镜像；等下去也有预算封顶，不会无限挂着。
        hooks.drain();
        if (hooks.mirrorHasPending()) {
            hooks.pause(200);
            return new SettledResult(false, current);
        }
        return new SettledResult(true, current);
    }
}
