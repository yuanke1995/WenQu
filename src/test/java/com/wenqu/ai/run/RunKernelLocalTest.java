package com.wenqu.ai.run;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Run 内核本地 MySQL 集成测试：状态 CAS、lease/fencing、挂起/答复/停止、过期收敛与命令幂等。 */
class RunKernelLocalTest {

    @Test
    void leaseWaitingAndAnswerCas() throws Exception {
        try (RunLocalDb db = RunLocalDb.open()) {
            assumeTrue(db.available(), "本机 MySQL 不可达，跳过本地集成测试");
            RunLocalFixture f = new RunLocalFixture(db.template(), 1, 2, 10);
            var first = RunLocalFixture.draft("r1", "s1", "u1");
            assertThat(f.quota.acquireRun("default", RunPrincipal.user("u1"), null)).as("建轮占位成功").isTrue();
            f.states.create(first, "run.created", "{}");
            assertThat(first.getStatus()).isEqualTo("QUEUED");
            assertThat(first.getNextSeq()).isEqualTo(1L);
            assertThat(f.quota.acquireRun("default", RunPrincipal.user("u1"), null)).as("用户活跃配额=1 已满").isFalse();
            assertThat(f.quota.acquireRun("default", RunPrincipal.apiKey("k1"), null)).as("API Key 独立配额桶").isTrue();
            assertThatThrownBy(() -> f.states.create(RunLocalFixture.draft("r2", "s1", "u1"), null, null))
                    .isInstanceOf(RuntimeException.class);

            var lease1 = f.states.claim("r1", "worker-a", Duration.ofMinutes(1));
            assertThat(lease1).isNotNull();
            assertThat(lease1.fencingToken()).isEqualTo(1L);
            assertThat(f.states.claim("r1", "worker-b", Duration.ofMinutes(1))).isNull();
            assertThat(f.states.renew(lease1, Duration.ofMinutes(1))).isTrue();
            assertThat(f.states.renew(new RunLease("r1", "worker-b", 1L, lease1.leaseUntil()),
                    Duration.ofSeconds(5))).isFalse();
            assertThat(f.states.markSucceeded("r1", 99L, null, null)).as("错误 fencing 不可写").isFalse();

            f.approvalMapper.insert(f.pendingCard("card-1", "r1", "s1"));
            assertThat(f.states.markWaitingHuman("r1", 1L,
                    new RunPendingSpec("interaction", "card-1", "approval_required", "{}"))).isTrue();
            var waiting = f.runMapper.findByRunId("r1");
            assertThat(waiting.getStatus()).isEqualTo("WAITING_HUMAN");
            assertThat(waiting.getLeaseOwner()).isNull();
            assertThat(waiting.getWaitingRef()).isEqualTo("card-1");

            var answer = new RunAnswerSpec("r1", "card-1", "APPROVED", "ok", "cmd-1", "{}", "idem-1", "u1");
            assertThat(f.interactions.answer(answer)).isEqualTo(AnswerOutcome.ACCEPTED);
            assertThat(f.interactions.answer(answer)).isEqualTo(AnswerOutcome.IDEMPOTENT);
            assertThat(f.approvalMapper.findStatusById("card-1")).isEqualTo("APPROVED");
            assertThat(f.runMapper.findByRunId("r1").getStatus()).isEqualTo("QUEUED");
            assertThat(f.commandStore.pending(RunStateService.OWNER_RUN, "r1")).hasSize(1);

            var lease2 = f.states.claim("r1", "worker-c", Duration.ofMinutes(1));
            assertThat(lease2.fencingToken()).isEqualTo(2L);
            assertThat(f.states.markSucceeded("r1", 1L, null, null)).as("旧 token 不能收尾").isFalse();
            assertThat(f.states.markSucceeded("r1", 2L, "run.done", "{}")).isTrue();
            assertThat(f.runMapper.findByRunId("r1").getStatus()).isEqualTo("SUCCEEDED");
            assertThat(f.eventStore.eventsAfter("r1", 1L)).extracting(e -> e.getEventType())
                    .contains("run.started", "approval_required", "interaction.resolved", "run.done");
        }
    }

    @Test
    void snapshotUpsertAndCommandIdempotency() throws Exception {
        try (RunLocalDb db = RunLocalDb.open()) {
            assumeTrue(db.available(), "本机 MySQL 不可达，跳过本地集成测试");
            RunLocalFixture f = new RunLocalFixture(db.template(), 8, 64, 512);
            f.states.create(RunLocalFixture.draft("r1", "s1", "u1"), null, null);
            f.eventStore.saveSnapshot("r1", 9L, "{\"content\":\"ok\"}");
            f.eventStore.saveSnapshot("r1", 9L, "{\"content\":\"ok2\"}");
            assertThat(f.eventStore.latestSnapshot("r1").getSnapshotJson()).contains("ok2");
            assertThat(f.eventStore.snapshotAtOrBefore("r1", 9L)).isNotNull();

            var c1 = f.commandWithIdem("cmd-x", "steer", "idem-x");
            var c2 = f.commandWithIdem("cmd-y", "steer", "idem-x");
            assertThat(f.commandStore.enqueue(c1).getId()).isEqualTo(c1.getId());
            assertThat(f.commandStore.enqueue(c2).getId()).isEqualTo(c1.getId());
            var locked = f.commandStore.lockNextPending("run", "r1");
            assertThat(locked.getKind()).isEqualTo("steer");
            assertThat(f.commandStore.consume(locked.getId())).isTrue();
            assertThat(f.commandStore.consume(locked.getId())).isFalse();
        }
    }

    @Test
    void stopAndExpiredLeaseConvergence() throws Exception {
        try (RunLocalDb db = RunLocalDb.open()) {
            assumeTrue(db.available(), "本机 MySQL 不可达，跳过本地集成测试");
            RunLocalFixture f = new RunLocalFixture(db.template(), 8, 64, 512);
            f.states.create(RunLocalFixture.draft("r3", "s3", "u3"), null, null);
            var lease3 = f.states.claim("r3", "worker-d", Duration.ofMinutes(1));
            assertThat(f.interactions.stop(new RunStopSpec("r3", null, "{}"))).isEqualTo(StopOutcome.REQUESTED);
            assertThat(f.runMapper.findByRunId("r3").getStatus()).isEqualTo("RUNNING");
            assertThat(f.interactions.markStoppedRunning("r3", 999L, "{}")).isFalse();
            assertThat(f.interactions.markStoppedRunning("r3", lease3.fencingToken(), "{}")).isTrue();
            assertThat(f.runMapper.findByRunId("r3").getStatus()).isEqualTo("STOPPED");

            f.states.create(RunLocalFixture.draft("r4", "s4", "u4"), null, null);
            assertThat(f.interactions.stop(new RunStopSpec("r4", null, "{}"))).isEqualTo(StopOutcome.STOPPED);
            assertThat(f.runMapper.findByRunId("r4").getStatus()).isEqualTo("STOPPED");

            f.states.create(RunLocalFixture.draft("r5", "s5", "u5"), null, null);
            assertThat(f.states.claim("r5", "worker-e", Duration.ofMillis(-1000L))).isNotNull();
            assertThat(f.interactions.interruptExpired("r5")).isTrue();
            var afterExpire = f.runMapper.findByRunId("r5");
            assertThat(afterExpire.getStatus()).isEqualTo("INTERRUPTED");
            assertThat(afterExpire.getErrorCode()).isEqualTo(RunStateService.ERROR_INTERRUPTED);
            assertThat(afterExpire.getLeaseOwner()).isNull();
            assertThat(f.states.claim("r5", "worker-f", Duration.ofMinutes(1)))
                    .as("INTERRUPTED 不自动重投").isNull();
        }
    }

    @Test
    void childFinishedWakesWaitingParentByCommand() throws Exception {
        try (RunLocalDb db = RunLocalDb.open()) {
            assumeTrue(db.available(), "本机 MySQL 不可达，跳过本地集成测试");
            RunLocalFixture f = new RunLocalFixture(db.template(), 8, 64, 512);
            f.states.create(RunLocalFixture.draft("rp", "sp", "u1"), null, null);
            var lease = f.states.claim("rp", "worker-p", Duration.ofMinutes(1));
            assertThat(f.states.markWaitingHuman("rp", lease.fencingToken(),
                    new RunPendingSpec("child", "sp", "run.waiting", "{}"))).isTrue();
            var childWake = new RunChildWakeService(f.runMapper, f.states, f.commandStore,
                    new org.springframework.beans.factory.ObjectProvider<>() {
                        @Override
                        public RunScheduler getObject() {
                            return null;
                        }

                        @Override
                        public RunScheduler getObject(Object... args) {
                            return null;
                        }

                        @Override
                        public RunScheduler getIfAvailable() {
                            return null;
                        }

                        @Override
                        public RunScheduler getIfUnique() {
                            return null;
                        }
                    });
            RunExecutionRegistry.markChildPending("sc", "sp");
            RunExecutionRegistry.clear();
            childWake.childFinished("sc", "sp");
            assertThat(f.runMapper.findByRunId("rp").getStatus()).isEqualTo("QUEUED");
            var cmds = f.commandStore.pending(RunStateService.OWNER_RUN, "rp");
            assertThat(cmds).hasSize(1);
            assertThat(cmds.get(0).getKind()).isEqualTo(RunChildWakeService.KIND_CHILD_RESUME);
        }
    }

    private static org.springframework.beans.factory.ObjectProvider<RunScheduler> noScheduler() {
        return new org.springframework.beans.factory.ObjectProvider<>() {
            @Override
            public RunScheduler getObject() {
                return null;
            }

            @Override
            public RunScheduler getObject(Object... args) {
                return null;
            }

            @Override
            public RunScheduler getIfAvailable() {
                return null;
            }

            @Override
            public RunScheduler getIfUnique() {
                return null;
            }
        };
    }

    @Test
    void persistedParentRunIdWakesParentOnChildTerminalAndScan() throws Exception {
        try (RunLocalDb db = RunLocalDb.open()) {
            assumeTrue(db.available(), "本机 MySQL 不可达，跳过本地集成测试");
            RunLocalFixture f = new RunLocalFixture(db.template(), 8, 64, 512);
            var childWake = new RunChildWakeService(f.runMapper, f.states, f.commandStore, noScheduler());
            // 场景一：子 Run 终态回调按 parent_run_id 唤醒等待中的父 Run
            f.states.create(RunLocalFixture.draft("parent1", "sp1", "u1"), null, null);
            var lp1 = f.states.claim("parent1", "w-p1", Duration.ofMinutes(1));
            assertThat(f.states.markWaitingHuman("parent1", lp1.fencingToken(),
                    new RunPendingSpec("child", "sp1", "run.waiting", "{}"))).isTrue();
            var c1 = RunLocalFixture.draft("child1", "sc1", "u1");
            c1.setParentRunId("parent1");
            f.states.create(c1, null, null);
            var lc1 = f.states.claim("child1", "w-c1", Duration.ofMinutes(1));
            assertThat(f.states.markSucceeded("child1", lc1.fencingToken(), null, null)).isTrue();
            assertThat(f.runMapper.findActiveChildRunId("parent1")).isNull();
            assertThat(f.runMapper.countChildren("parent1")).isEqualTo(1L);
            childWake.onChildTerminal("child1");
            assertThat(f.runMapper.findByRunId("parent1").getStatus()).isEqualTo("QUEUED");
            assertThat(f.commandStore.pending(RunStateService.OWNER_RUN, "parent1"))
                    .extracting(c -> c.getKind()).containsExactly(RunChildWakeService.KIND_CHILD_RESUME);

            // 场景二：进程重启后调度扫描发现父 WAITING_HUMAN(child) 且子已全部终态，补写唤醒命令
            f.states.create(RunLocalFixture.draft("parent2", "sp2", "u2"), null, null);
            var lp2 = f.states.claim("parent2", "w-p2", Duration.ofMinutes(1));
            assertThat(f.states.markWaitingHuman("parent2", lp2.fencingToken(),
                    new RunPendingSpec("child", "sp2", "run.waiting", "{}"))).isTrue();
            var c2 = RunLocalFixture.draft("child2", "sc2", "u2");
            c2.setParentRunId("parent2");
            f.states.create(c2, null, null);
            var lc2 = f.states.claim("child2", "w-c2", Duration.ofMinutes(1));
            assertThat(f.states.markSucceeded("child2", lc2.fencingToken(), null, null)).isTrue();
            childWake.recoverWaitingChildParents();
            assertThat(f.runMapper.findByRunId("parent2").getStatus()).isEqualTo("QUEUED");
            assertThat(f.commandStore.pending(RunStateService.OWNER_RUN, "parent2"))
                    .extracting(c -> c.getKind()).containsExactly(RunChildWakeService.KIND_CHILD_RESUME);
        }
    }
}
