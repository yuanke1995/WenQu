package com.wenqu.ai.agent.subagent;

import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.agent.hitl.HitlDecisionService;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.service.CollectingSseEmitter;
import com.wenqu.ai.service.ConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.function.Function;

/**
 * 子智能体分支的单支运行编排：跑子轮、帧采集、超时收口、回报组装与落账。
 *
 * <p>从 {@link SubAgentBranchRuntime} 拆出，把分支生命周期收口在一个执行器里。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SubAgentBranchExecutor {

    private final ConfigService configService;
    private final ChatRunRuntime runtime;
    private final HitlDecisionService hitl;
    private final SubAgentBranchRegistry registry;
    private final SubAgentBranchLedger ledger;
    private final SubAgentBranchResultSupport resultSupport;
    private final SubAgentBranchLiveBridge liveBridge;

    /** 单次分支运行需要的父轮上下文。 */
    private record RunParams(SubAgentBranchRuntime.TurnRunner turn, String parentSessionId, String parentTurnId,
                             String userId, boolean guestMode, boolean apiKey, SseEmitter parentEmitter,
                             String inheritedApprovalMode, String source,
                             Function<String, Runnable> intoText) {
    }

    BranchRunner create(SubAgentBranchRuntime.TurnRunner turn, String parentSessionId, String parentTurnId,
                        String userId, boolean guestMode, boolean apiKey, SseEmitter parentEmitter,
                        String inheritedApprovalMode, String source,
                        Function<String, Runnable> intoText) {
        RunParams params = new RunParams(turn, parentSessionId, parentTurnId, userId, guestMode, apiKey,
                parentEmitter, inheritedApprovalMode, source, intoText);
        return req -> run(req, params);
    }

    /**
     * 子助手强制同步等待秒数：框架 ctx（{@code FrameworkSessions}）与分支自身收口共用这一份。
     * <p>同步等待上限为平台常量（{@code ConfigDefaults.AGENT_SPAWN_SYNC_TIMEOUT_SECONDS}，
     * 0=自动：取 max(咨询预算, 审批预算) + 60s，夹在 [60, 600]（框架上限）。
     */
    public static int spawnSyncTimeoutSeconds(ConfigService configService) {
        int configured = ConfigDefaults.AGENT_SPAWN_SYNC_TIMEOUT_SECONDS;
        if (configured > 0){ return Math.min(600, Math.max(30, configured)); }
        long budget = Math.max((long) ConfigDefaults.AGENT_CONSULT_TIMEOUT_MS,
                configService.getLong("chat.approvalTimeoutMs", 600_000L));
        return (int) Math.min(600L, Math.max(60L, budget / 1000L + 60L));
    }

    private BranchReport run(BranchRequest req, RunParams p) {
        long start = System.currentTimeMillis();
        CollectingSseEmitter sink = new CollectingSseEmitter();
        final int branchIndex = Math.max(0, req.branchIndex());
        SubAgentBranchCapture capture = new SubAgentBranchCapture(runtime, req, sink, p.parentEmitter(),
                p.parentSessionId(), branchIndex);
        capture.attach();
        String childSession = null;
        Runnable liveCloser = null;
        boolean registered = false;
        try {
            childSession = registry.childSessionFor(req);
            if (req.conversation() != null){ req.conversation().childSessionId(childSession); }
            liveBridge.initTeam(req, childSession);
            registry.register(p.parentSessionId(), childSession, req.userId(), sink);
            registered = true;
            // 未读团队消息的注入交给框架 InboxMiddleware（MessageBus 收件箱在模型步前 drain），
            // 不再从自研事件账本读 team_message。
            // 子轮正文直播：分支轮同样是 headless 轮，父轮的 forwardProcess 白名单刻意不含
            // token/thinking（那是「步骤」不是「正文」）。
            liveCloser = liveBridge.startLive(childSession, sink, p.intoText());
            p.turn().run(buildCommand(req, childSession, p), sink);
            BranchReport early = awaitOrFailure(req, childSession, sink, start, capture);
            if (early != null) {
                return early;
            }
            BranchReport rep = buildDoneReport(req, childSession, sink, capture, start, p);
            ledger.writeRunLedger(req, rep, capture.runFrames());
            return rep;
        } catch (Exception e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            log.warn("[SUBAGENT] 全循环分支异常（按失败降级，不影响主链路）{}: {}",
                    req.describe(), cause.toString());
            BranchReport rep = BranchReport.failed(BranchReport.FAILED, cause.toString(),
                    System.currentTimeMillis() - start, capture.workSteps());
            ledger.writeRunLedger(req, rep, capture.runFrames());
            return rep;
        } finally {
            if (registered){ registry.unregister(p.parentSessionId(), childSession); }
            if (liveCloser != null) {
                try { liveCloser.run(); } catch (RuntimeException ignored) { /* 订阅已摘 */ }
            }
            if (childSession != null) {
                registry.markPendingTerminal(req.userId(), childSession);
            }
            // 收集型通道不触发 onCompletion，登记必须主动清（否则整轮台账与断开表挂着引用）
            ChatRunRuntime.forgetSseChannel(sink);
            if (childSession != null && req.teamMode()) {
                liveBridge.finishTeam(req, childSession);
            }
            // 临时子会话不在分支结束时删：同一轮的 agent_send 要续用它的上下文，
            // 审批放行也按根会话生效。统一在父轮收尾时由 cleanupChildSessions 回收。
        }
    }

    private ChatCommand buildCommand(BranchRequest req, String childSession, RunParams p) {
        return ChatCommand.builder()
                .sessionId(childSession)
                .question(req.question())
                .userId(req.userId())
                .userImages(List.of())
                .attachments(List.of())
                .skills(List.of())
                .agentId(req.childAgentId())
                .modelOverride(req.modelRef())
                .guestMode(p.guestMode())
                // 子轮继承父轮的 API Key 收窄口径：否则 Key 派一支子智能体就能重新拿到文件/命令工具
                .apiKey(p.apiKey())
                .subagentDepth(req.depth())
                .parentBrief(req.parentBrief())
                .parentSessionId(req.parentSessionId())
                .parentTurnId(p.parentTurnId())
                .rootSessionId(registry.rootFor(req))
                // 「父 ∪ 子」口径的父侧：父轮本轮的库级墙原样带进子轮的范围解析
                .parentScopeKbIds(req.parentScopeKbIds() == null
                        ? null : List.copyOf(req.parentScopeKbIds()))
                .inheritedApprovalMode(p.inheritedApprovalMode())
                .source(p.source())
                // 团队模式：成员跑在持久 team 会话里，带成员身份与根 id
                .teamMode(req.teamMode())
                .memberSessionId(req.teamMode() ? childSession : null)
                .memberName(req.memberName())
                .teamRootSessionId(req.teamMode()
                        ? (req.teamRootSessionId() == null ? req.parentSessionId() : req.teamRootSessionId())
                        : null)
                .build();
    }

    private BranchReport awaitOrFailure(BranchRequest req, String childSession, CollectingSseEmitter sink,
                                        long start, SubAgentBranchCapture capture) {
        boolean settled = awaitSettled(req, childSession, sink, start);
        if (!settled) {
            // 超时必须把那一支叫停：它还在流水线里跑，而父轮已经不等它了。
            // 不叫停的后果是"删了一条还在被写的会话"+"一条线程被派出去的任务占住"，
            // 并发几轮之后问答池就被没人等的分支填满。
            runtime.stopTurn(childSession, req.userId());
            BranchReport rep = BranchReport.failed(BranchReport.TIMEOUT,
                    "分支超时（" + req.timeoutMs() / 1000 + " 秒）", System.currentTimeMillis() - start,
                    capture.workSteps());
            ledger.writeRunLedger(req, rep, capture.runFrames());
            return rep;
        }
        if (sink.lastError() != null && !sink.lastError().isBlank()) {
            BranchReport rep = BranchReport.failed(BranchReport.FAILED, sink.lastError(),
                    System.currentTimeMillis() - start, capture.workSteps());
            ledger.writeRunLedger(req, rep, capture.runFrames());
            return rep;
        }
        String answer = sink.answer() == null ? "" : sink.answer().strip();
        if (answer.isBlank()) {
            BranchReport rep = BranchReport.failed(BranchReport.FAILED, "子智能体未产生回答",
                    System.currentTimeMillis() - start, capture.workSteps());
            ledger.writeRunLedger(req, rep, capture.runFrames());
            return rep;
        }
        return null;
    }

    private boolean awaitSettled(BranchRequest req, String childSession, CollectingSseEmitter sink, long start) {
        // 强制同步时父轮会一直等到这里返回。分支必须在 force_sync 截止前收口（留 5s 让回报送达），
        // 否则会出现「父轮报同步超时、子轮还在跑」的孤儿。没有开强制同步时不做这道硬截止。
        long forceSyncMs = ConfigDefaults.AGENT_SPAWN_FORCE_SYNC
                ? spawnSyncTimeoutSeconds(configService) * 1000L : 0L;
        long hardDeadline = forceSyncMs > 0 ? start + forceSyncMs - 5_000L : Long.MAX_VALUE;
        long firstWait = req.timeoutMs();
        if (hardDeadline != Long.MAX_VALUE) {
            firstWait = Math.min(firstWait, Math.max(1_000L, hardDeadline - System.currentTimeMillis()));
        }
        boolean settled = sink.awaitDone(firstWait);
        if (!settled) {
            // 有人正在等答复（审批/提问/计划）时不要先杀子轮：它卡在人的手上，
            // 按那一类卡自己的剩余预算再等一段，让引擎先按 TIMEOUT 干净收口。
            long remain = hitl.pendingInteractionRemainingMs(childSession, req.userId());
            // 没有待交互也给 5s 收尾：子轮可能正在写 Timeout 终态，掐在同一毫秒会把收口截断
            long grace = remain > 0 ? remain + 60_000L : 5_000L;
            if (hardDeadline != Long.MAX_VALUE) {
                grace = Math.min(grace, Math.max(0L, hardDeadline - System.currentTimeMillis()));
            }
            if (grace > 0) {
                log.info("[SUBAGENT] 超时宽限 {}ms（待交互剩余 {}ms）: session={}", grace, remain, childSession);
                settled = sink.awaitDone(grace);
            }
        }
        return settled;
    }

    private BranchReport buildDoneReport(BranchRequest req, String childSession, CollectingSseEmitter sink,
                                         SubAgentBranchCapture capture, long start, RunParams p) {
        String answer = sink.answer() == null ? "" : sink.answer().strip();
        // 子轮的引用/图片表是父轮续编编号的依据（done 载荷里那份是<b>已签名</b>的展示副本，
        // 存进回报前先把签名参数剥掉，回到与主链路一致的原始 URL）
        var parsed = resultSupport.parseDone(sink.donePayload(), capture.workSteps());
        // 产物收养：子轮交付的东西归到父会话，用户在父轮里就点得到（跑完即删的临时会话留不住它）
        var artifacts = resultSupport.adoptArtifacts(childSession, p.parentSessionId());
        long ms = System.currentTimeMillis() - start;
        log.info("[SUBAGENT] 全循环分支完成 {}：正文 {}字 引用 {} 条 工具步 {} 产物 {} 个 耗时 {}ms",
                req.describe(), answer.length(), parsed.childSources().size(), parsed.steps(),
                artifacts.files().size(), ms);
        return new BranchReport(BranchReport.DONE, answer, List.copyOf(parsed.childSources()),
                List.copyOf(parsed.childImages()), parsed.steps(), List.copyOf(capture.workSteps()),
                List.copyOf(artifacts.files()), List.copyOf(artifacts.details()), ms, null);
    }
}
