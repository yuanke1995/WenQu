package com.wenqu.ai.agentx.turn;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import io.agentscope.core.session.SessionEvent;
import io.agentscope.harness.agent.session.AgentSession;

/** 跟随循环骨架的分支顺序：状态迁移与退出判定（人在回路通过挂起退出，不再轮询等超时）。 */
class TurnFollowLoopRunTest {

    @Test
    @DisplayName("启动后收到停止：置 stopped、发中断，结果保留当前任务")
    void launchThenStop() {
        FakeHooks hooks = new FakeHooks();
        hooks.stopRequested = true;
        AgentSession.Task current = task("running");

        TurnFollowLoop.LoopResult result = new TurnFollowLoop().run(ctx(current, hooks), hooks);

        assertThat(hooks.interrupts).isEqualTo(1);
        assertThat(result.current()).isEqualTo(current);
    }

    @Test
    @org.junit.jupiter.api.Timeout(3)
    @DisplayName("连续无进展：置 stalled、发中断与警示")
    void stallStops() {
        FakeHooks hooks = new FakeHooks();
        hooks.progressStalled = true;

        new TurnFollowLoop().run(ctx(task("running"), hooks), hooks);

        assertThat(hooks.interrupts).isEqualTo(1);
        assertThat(hooks.warnStalls).isEqualTo(1);
        assertThat(hooks.warns).isEmpty();
    }

    @Test
    @DisplayName("恰好答完的那轮：无进展标记不算空转，按正常轮收")
    void settledTurnIsNotStall() {
        FakeHooks hooks = new FakeHooks();
        hooks.progressStalled = true;

        new TurnFollowLoop().run(ctx(task("completed"), hooks), hooks);

        assertThat(hooks.warnStalls).isZero();
        assertThat(hooks.interrupts).isZero();
        assertThat(hooks.pauses).containsExactly(150L);
    }

    @Test
    @DisplayName("计划被取代：只中断，不置 stopped/stalled")
    void planSupersededInterrupts() {
        FakeHooks hooks = new FakeHooks();
        hooks.planSuperseded = true;

        new TurnFollowLoop().run(ctx(task("running"), hooks), hooks);

        assertThat(hooks.interrupts).isEqualTo(1);
        assertThat(hooks.warnStalls).isZero();
        assertThat(hooks.warns).isEmpty();
    }

    @Test
    @DisplayName("有待办：播报后挂起退出，不等待、不轮询、不超时")
    void pendingSuspendsLoop() {
        FakeHooks hooks = new FakeHooks();
        hooks.hasPending = true;
        hooks.pending = Map.of("req-1", event());
        TurnFollowLoop loop = new TurnFollowLoop();

        TurnFollowLoop.LoopResult result = loop.run(ctx(task("running"), hooks), hooks);

        assertThat(loop.suspended()).isTrue();
        assertThat(hooks.announced).isEqualTo(1);
        assertThat(hooks.pauses).isEmpty();
        assertThat(hooks.warns).isEmpty();
        assertThat(hooks.interrupts).isZero();
        assertThat(result.current()).isNotNull();
    }

    @Test
    @DisplayName("挂起唤醒复用同一循环对象：再次进入先清 suspended，停止后不再被判成再次挂起")
    void rerunAfterSuspendResetsFlag() {
        FakeHooks hooks = new FakeHooks();
        hooks.hasPending = true;
        hooks.pending = Map.of("req-1", event());
        TurnFollowLoop loop = new TurnFollowLoop();
        loop.run(ctx(task("running"), hooks), hooks);
        assertThat(loop.suspended()).isTrue();

        hooks.hasPending = false;
        hooks.stopRequested = true;
        loop.run(ctx(task("running"), hooks), hooks);

        assertThat(loop.suspended()).isFalse();
        assertThat(hooks.interrupts).isEqualTo(1);
    }

    @Test
    @DisplayName("任务已结算：走 afterSettled 的补读，干净则退出")
    void settledBreaksAfterRecheck() {
        FakeHooks hooks = new FakeHooks();

        new TurnFollowLoop().run(ctx(task("completed"), hooks), hooks);

        assertThat(hooks.drains).isEqualTo(3);   // 主循环 1 次 + afterSettled 补读 2 次
        assertThat(hooks.retrieves).isEqualTo(2);
        assertThat(hooks.pauses).containsExactly(150L);
    }

    private static TurnFollowLoop.RunContext ctx(AgentSession.Task current, FakeHooks hooks) {
        return new TurnFollowLoop.RunContext(current, 10_000, 10_000);
    }

    private static AgentSession.Task task(String status) {
        return new AgentSession.Task("cmd-1", "turn-1", "run-1", status, null);
    }

    private static SessionEvent event() {
        return new SessionEvent(1, "e1", 1L, 0L, "interaction/requested", null, "turn-1", false, "{}");
    }

    private static final class FakeHooks implements TurnFollowLoop.Hooks {
        long now;
        boolean stopRequested;
        boolean planSuperseded;
        boolean progressStalled;
        boolean takeWrapUp;
        boolean hasPending;
        boolean activeRunsEmpty = true;
        Map<String, SessionEvent> pending = new LinkedHashMap<>();
        AgentSession.Task latestTask;
        int announced;
        int interrupts;
        int warnStalls;
        int drains;
        int retrieves;
        final List<String> warns = new ArrayList<>();
        final List<Long> pauses = new ArrayList<>();

        @Override
        public long now() {
            return now;
        }

        @Override
        public void pause(long millis) {
            pauses.add(millis);
            if (pauses.size() > 200) {
                throw new IllegalStateException("loop guard: 空转不止血，pauses=" + pauses.size());
            }
            now += millis;
        }

        @Override
        public long drain(long cursor, long emitFrom) {
            drains++;
            return cursor + 1;
        }

        @Override
        public boolean takePendingChanged() {
            return false;
        }

        @Override
        public boolean takeTaskChanged() {
            return false;
        }

        @Override
        public boolean takeMessageChanged() {
            return false;
        }

        @Override
        public void emitLiveUsage(long[] usageStamp, boolean messageChanged) {
        }

        @Override
        public int emitRetrieved(int announcedRefs) {
            retrieves++;
            return announcedRefs;
        }

        @Override
        public boolean planSuperseded() {
            return planSuperseded;
        }

        @Override
        public void interrupt() {
            interrupts++;
        }

        @Override
        public void announcePending(Map<String, SessionEvent> pending) {
            announced++;
        }

        @Override
        public boolean stopRequested() {
            return stopRequested;
        }

        @Override
        public void steerWrapUp() {
        }

        @Override
        public boolean takeWrapUp() {
            return takeWrapUp;
        }

        @Override
        public boolean progressStalled() {
            return progressStalled;
        }

        @Override
        public void warn(String text) {
            warns.add(text);
        }

        @Override
        public void warnStall() {
            warnStalls++;
        }

        @Override
        public boolean hasPending() {
            return hasPending;
        }

        @Override
        public Map<String, SessionEvent> pendingSnapshot() {
            return pending;
        }

        @Override
        public Map<String, SessionEvent> pending() {
            return new LinkedHashMap<>();
        }

        @Override
        public AgentSession.Task latestTask(AgentSession.Task known) {
            return latestTask;
        }

        @Override
        public boolean activeRunsEmpty() {
            return activeRunsEmpty;
        }
    }
}
