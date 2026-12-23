package com.wenqu.ai.service.eval;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Service;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.mapper.AgentEvalRunMapper;
import com.wenqu.ai.model.AgentEvalCase;
import com.wenqu.ai.model.AgentEvalRun;
import com.wenqu.ai.model.AgentEvalSuite;
import com.wenqu.ai.model.Notification;
import com.wenqu.ai.service.task.TaskChannels;
import com.wenqu.ai.service.task.TaskEventHub;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.util.TenantContext;
import com.wenqu.ai.service.org.NotificationService;
import com.wenqu.ai.thread.ManagedPools;
import lombok.extern.slf4j.Slf4j;

/**
 * 智能体评测执行器：一题一轮走<b>真实问答流水线</b>（检索/人设/工具/引用与网页问答完全一致，
 * {@code source=eval} 让需人工确认的工具按「无在场通道」语义自动拒绝——评测只读，不执行副作用工具）。
 * <p>
 * 执行口径（智能体评测立项方案.md §3.5/§6.2）：
 * <ul>
 *   <li>每题 {@code kind=temp} 临时会话，跑完连同消息一起删（finally 兜底），结果表留存答案/引用/指标快照；</li>
 *   <li>专用 daemon 池（2 线程）= 全局并发上限，不占问答流水线线程池；每智能体 1 个运行在 Service 层闸；</li>
 *   <li>单题超时 3 分钟、单次总预算 15 分钟（平台固定）；</li>
 *   <li>可取消：取消标记逐题检查 + 在跑那一题 {@code ChatRunRuntime#stopTurn} 叫停，已完成结果保留；</li>
 *   <li>评判模型调用以 {@code UsageAttr(kind=eval)} 入账（同步通道，runner 线程同线程调用成立）；
 *       作答调用照常走 chat 记账归触发用户。</li>
 * </ul>
 *
 * @author yuanke
 */
@Slf4j
@Service
public class AgentEvalRunner {

    private final AgentEvalRunMapper runMapper;
    private final ChatRunRuntime chatRunRuntime;
    private final AgentEvalScorer scorer;
    private final NotificationService notificationService;
    private final AgentEvalCaseExecutor caseExecutor;
    private final TaskEventHub eventHub;

    /** 运行注册表：runId → 取消标记 / 在跑会话 / 展示名（取消入口与执行体两端共用） */
    private final Map<String, RunCtx> active = new ConcurrentHashMap<>();

    static final class RunCtx {
        final String uid;
        final String agentName;
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final AtomicReference<String> currentSession = new AtomicReference<>();

        RunCtx(String uid, String agentName) {
            this.uid = uid;
            this.agentName = agentName;
        }
    }

    /** daemon 池：2 线程 = 全局并发 2（plan §3.5）。评测是分钟级批任务，勿并入共享池 */
    private final ExecutorService pool = ManagedPools.fixed("agent-eval", 2, true);

    public AgentEvalRunner(AgentEvalRunMapper runMapper,
                           ChatRunRuntime chatRunRuntime, AgentEvalScorer scorer,
                           NotificationService notificationService,
                           AgentEvalCaseExecutor caseExecutor,
                           TaskEventHub eventHub) {
        this.runMapper = runMapper;
        this.chatRunRuntime = chatRunRuntime;
        this.scorer = scorer;
        this.notificationService = notificationService;
        this.caseExecutor = caseExecutor;
        this.eventHub = eventHub;
    }

    // ==================== 对外 ====================

    /**
     * 提交执行（Service 已做完闸门与 run 落库；cases 为已启用的执行清单，顺序稳定）。
     * <p>
     * <b>身份与租户随任务一起走</b>（同 {@link com.wenqu.ai.thread.ThreadPoolManager} 的口径）：
     * 评测线程没有请求上下文，租户会退化成「未绑定」——写库落到 DB 默认租户（default），
     * 读侧却按发起人的真实租户过滤，于是<b>运行行看得见、逐条结果行读不到</b>；
     * 临时会话同样落错租户，问答流水线按真实租户查会话必然查不到（会话行不可用），
     * 整轮问答直接报错——评测因此恒为 0 分，且看不出原因。
     */
    public void submit(AgentEvalRun run, AgentEvalSuite suite, String agentName, List<AgentEvalCase> cases) {
        RunCtx ctx = new RunCtx(run.getCreatedBy(), agentName);
        active.put(run.getId(), ctx);
        // 提交侧捕获（此刻身份与租户还在请求线程上）
        RequestUser.Snapshot identity = RequestUser.snapshot();
        String tenant = TenantContext.boundTenant();
        if (tenant == null && run.getCreatedBy() != null) {
            tenant = TenantContext.resolveFor(run.getCreatedBy());
        }
        final String finalTenant = tenant;
        pool.submit(() -> {
            RequestUser.clear();
            TenantContext.clear();
            try {
                if (finalTenant != null){ TenantContext.bind(finalTenant); }
                try (AutoCloseable ignored = RequestUser.restore(identity)) {
                    execute(run, suite, cases, ctx);
                }
            } catch (Exception e) {
                log.warn("[FAIL-LOUD] 评测运行 {} 执行异常: {}", run.getId(), e.getMessage(), e);
            } finally {
                RequestUser.clear();
                TenantContext.clear();
                active.remove(run.getId());
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("runId", run.getId());
                payload.put("agentId", run.getAgentId());
                payload.put("running", false);
                eventHub.publish(TaskChannels.agentEvalRun(run.getId()), "agent_eval_run", payload);
                eventHub.publish(TaskChannels.AGENT_EVAL_SUMMARY, "agent_eval_summary", payload);
            }
        });
    }

    /** 取消：置标记 + 叫停在跑那一题。返回 false = 该运行不在本实例跑（已结束/重启清理过） */
    public boolean cancel(String runId) {
        RunCtx ctx = active.get(runId);
        if (ctx == null){ return false; }
        ctx.cancelled.set(true);
        String sid = ctx.currentSession.get();
        if (sid != null) {
            try {
                chatRunRuntime.stopTurn(sid, ctx.uid);
            } catch (Exception e) {
                log.debug("[AGENT-EVAL] 取消在跑用例失败（不影响取消标记）run={}: {}", runId, e.getMessage());
            }
        }
        return true;
    }

    // ==================== 执行体 ====================

    private void execute(AgentEvalRun run, AgentEvalSuite suite, List<AgentEvalCase> cases, RunCtx ctx) {
        String uid = run.getCreatedBy();
        long perCaseTimeoutMs = Math.max(30_000, (long) ConfigDefaults.AGENT_EVAL_PER_CASE_TIMEOUT_MS);
        long runTimeoutMs = Math.max(perCaseTimeoutMs, (long) ConfigDefaults.AGENT_EVAL_RUN_TIMEOUT_MS);
        long deadline = System.currentTimeMillis() + runTimeoutMs;
        int passed = 0;
        long latencySum = 0;
        long tokensSum = 0;
        double scoreSum = 0;
        int scored = 0;
        int executed = 0;
        String fatal = null;
        try {
            for (AgentEvalCase c : cases) {
                if (ctx.cancelled.get()){ break; }
                long caseStart = System.currentTimeMillis();
                if (caseStart >= deadline) {
                    fatal = "总预算用尽（" + (runTimeoutMs / 60_000) + " 分钟），剩余用例未执行";
                    break;
                }
                AgentEvalCaseExecutor.CaseTurn turn =
                        runCase(run, c, ctx, Math.min(perCaseTimeoutMs, deadline - caseStart));
                executed++;
                Map<String, Object> progress = new LinkedHashMap<>();
                progress.put("runId", run.getId());
                progress.put("agentId", run.getAgentId());
                progress.put("running", true);
                progress.put("done", executed);
                progress.put("total", cases.size());
                eventHub.publish(TaskChannels.agentEvalRun(run.getId()), "agent_eval_run", progress);
                latencySum += turn.latencyMs();
                tokensSum += turn.tokens();
                if (turn.result().getPassed() != null && turn.result().getPassed() == 1){ passed++; }
                if (turn.result().getScore() != null) {
                    scoreSum += turn.result().getScore();
                    scored++;
                }
            }
        } catch (Exception e) {
            log.warn("[FAIL-LOUD] 评测运行 {} 执行异常: {}", run.getId(), e.getMessage(), e);
            fatal = "执行异常：" + trim(String.valueOf(e.getMessage()), 300);
        }
        finalizeRun(run, suite, ctx.agentName, new RunStats(cases.size(), executed, passed, scored,
                scoreSum, latencySum, tokensSum, ctx.cancelled.get(), fatal));
    }

    /** 一轮运行收口所需的聚合指标与终态。 */
    private record RunStats(int total, int executed, int passed, int scored, double scoreSum,
                            long latencySum, long tokensSum, boolean cancelled, String fatal) {
    }

    /** 单题：临时会话 → 完整问答一轮 → 评分 → 写 result。会话清理在 finally，异常也不泄漏 */
    private AgentEvalCaseExecutor.CaseTurn runCase(AgentEvalRun run, AgentEvalCase c, RunCtx ctx,
                                                   long timeoutMs) {
        return caseExecutor.runCase(run, c, ctx, timeoutMs);
    }

    /** 运行收口：聚合指标 + 终态 + 站内通知（通知旁路语义，失败不影响收口） */
private void finalizeRun(AgentEvalRun run, AgentEvalSuite suite, String agentName, RunStats stats) {
        int total = stats.total();
        int executed = stats.executed();
        int passed = stats.passed();
        int scored = stats.scored();
        try {
            AgentEvalRun update = runMapper.selectById(run.getId());
            if (update == null){ return; }
            update.setTotal(total);
            update.setPassed(passed);
            if (executed > 0) {
                update.setPassRate(round2(passed * 100.0 / executed));
                update.setAvgLatencyMs(stats.latencySum() / executed);
            } else {
                update.setPassRate(null);
                update.setAvgLatencyMs(null);
            }
            update.setAvgScore(scored == 0 ? null : round2(stats.scoreSum() / scored));
            update.setTotalTokens(stats.tokensSum());
            update.setFinishedAt(LocalDateTime.now());
            if (stats.fatal() != null) {
                update.setStatus("failed");
                update.setError(stats.fatal());
            } else if (stats.cancelled()) {
                update.setStatus("cancelled");
                update.setError("已取消：已完成 " + executed + "/" + total + " 条，结果保留");
            } else {
                update.setStatus("succeeded");
            }
            runMapper.updateById(update);
            notifyOutcome(update, suite, agentName, executed, total);
            log.info("[AGENT-EVAL] 运行 {} 结束：status={} {}/{} 通过率={} 平均分={}",
                    run.getId(), update.getStatus(), passed, executed, update.getPassRate(), update.getAvgScore());
        } catch (Exception e) {
            log.warn("[FAIL-LOUD] 评测运行收口失败 run={}: {}", run.getId(), e.getMessage());
        }
    }

    private void notifyOutcome(AgentEvalRun run, AgentEvalSuite suite, String agentName, int executed, int total) {
        String name = agentName == null || agentName.isBlank() ? run.getAgentId() : agentName;
        try {
            String title;
            String content;
            if ("succeeded".equals(run.getStatus())) {
                title = "评测完成：" + name + " 通过率 "
                        + AgentEvalScorer.trimNum(run.getPassRate() == null ? 0 : run.getPassRate()) + "%";
                content = gateLine(run, suite) + "，共 " + executed + "/" + total + " 条。点击查看逐条结果。";
            } else if ("cancelled".equals(run.getStatus())) {
                title = "评测已取消：" + name;
                content = run.getError() == null ? "本轮回归被取消。" : run.getError();
            } else {
                title = "评测失败：" + name;
                content = run.getError() == null ? "本轮回归未完成，详情见运行历史。" : run.getError();
            }
            notificationService.create(new NotificationService.NotifyCmd(run.getCreatedBy(),
                    "failed".equals(run.getStatus()) ? Notification.TYPE_AGENT_EVAL_FAILED
                            : Notification.TYPE_AGENT_EVAL_DONE,
                    title, content, "agentEval", run.getAgentId()));
        } catch (Exception e) {
            log.debug("[AGENT-EVAL] 站内通知发送失败（不影响收口）: {}", e.getMessage());
        }
    }

    private String gateLine(AgentEvalRun run, AgentEvalSuite suite) {
        Double threshold = run.getThresholdRate() != null ? run.getThresholdRate() : suite.getThresholdRate();
        double th = threshold == null ? 80 : threshold;
        Double rate = run.getPassRate();
        if (rate == null){ return "本轮无有效结果"; }
        return (rate >= th ? "达标（门槛 " : "低于门槛（门槛 ") + AgentEvalScorer.trimNum(th) + "%）";
    }

    // ==================== 小工具 ====================

    private static String trim(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() > max ? s.substring(0, max) : s;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
