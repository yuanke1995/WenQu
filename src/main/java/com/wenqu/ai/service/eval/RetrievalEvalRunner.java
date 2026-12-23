package com.wenqu.ai.service.eval;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Service;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.mapper.RetrievalEvalRunMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.RetrievalEvalCase;
import com.wenqu.ai.model.RetrievalEvalRun;
import com.wenqu.ai.model.RetrievalEvalSet;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.eval.RetrievalEvalFinishInput;
import com.wenqu.ai.service.user.UserRoleService;
import lombok.extern.slf4j.Slf4j;

/**
 * 检索评估异步执行器：每组一个任务，逐题落库并推进度，可取消。
 * <p>与智能体评测不同，这里不跑完整问答，只跑检索；单题毫秒级，因此逐题落库
 * 既能让界面实时看到进度，也能在取消/重启时保留已完成结果。
 */
@Slf4j
@Service
public class RetrievalEvalRunner {

    private final RetrievalEvalRunMapper runMapper;
    private final RetrievalEvaluationService evaluationService;
    private final UserMapper userMapper;
    private final UserRoleService userRoleService;
    private final RetrievalEvalGateService gateService;
    private final RetrievalEvalCasePreparer casePreparer;
    private final RetrievalEvalCasePersister casePersister;
    private final RetrievalEvalNotifier notifier;
    private final RetrievalEvalGroupExecutor groupExecutor;
    private final RetrievalEvalReportAssembler reportAssembler;

    private final Map<String, Ctx> active = new ConcurrentHashMap<>();

    private static final class Ctx {
        final String uid;
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final AtomicInteger done = new AtomicInteger();
        volatile int total;

        Ctx(String uid) {
            this.uid = uid;
        }
    }

    static java.util.Collection<String> scopeKbIds(RetrievalEvalRun run) {
        String scope = run == null ? null : run.getScopeKbId();
        if (scope == null || scope.isBlank()){ return null; }
        String trimmed = scope.trim();
        return trimmed.isEmpty() ? null : List.of(trimmed);
    }

    public RetrievalEvalRunner(RetrievalEvalRunMapper runMapper,
                               RetrievalEvaluationService evaluationService,
                               UserMapper userMapper,
                               UserRoleService userRoleService,
                               RetrievalEvalGateService gateService,
                               RetrievalEvalCasePreparer casePreparer,
                               RetrievalEvalCasePersister casePersister,
                               RetrievalEvalNotifier notifier,
                               RetrievalEvalGroupExecutor groupExecutor,
                               RetrievalEvalReportAssembler reportAssembler) {
        this.runMapper = runMapper;
        this.evaluationService = evaluationService;
        this.userMapper = userMapper;
        this.userRoleService = userRoleService;
        this.gateService = gateService;
        this.casePreparer = casePreparer;
        this.casePersister = casePersister;
        this.notifier = notifier;
        this.groupExecutor = groupExecutor;
        this.reportAssembler = reportAssembler;
    }

    /** 提交运行（RunService 已完成参数校验与 run 落库）。 */
    public void submit(RetrievalEvalRun run, List<RetrievalEvalCase> caseEntities,
                       List<RetrievalEvaluationService.EvalParams> groups, List<Integer> ks,
                       boolean includeJudge) {
        Ctx ctx = new Ctx(run.getCreatedBy() == null ? RequestUser.uid() : run.getCreatedBy());
        active.put(run.getId(), ctx);
        groupExecutor.submit(() -> {
            try {
                // ==================== 执行 ====================
                long start = System.currentTimeMillis();
                String uid = ctx.uid;
                var u = userMapper.selectById(uid);
                String dept = u == null ? null : u.getDepartmentId();
                String role = u == null ? "user" : userRoleService.primaryRole(uid);
                Map<String, RetrievalEvalCase> caseById = new HashMap<>();
                for (RetrievalEvalCase c : caseEntities){ caseById.put(c.getId(), c); }

                var revalidated = casePreparer.prepare(caseEntities);
                var liveCases = revalidated.cases();
                if (liveCases.isEmpty()) {
                    failRun(run.getId(), "没有可执行的用例（评估集为空或期望块全部失效）");
                    return;
                }
                Set<String> deprecated = evaluationService.loadDeprecatedKnowledgeIds();
                List<String> violations = Collections.synchronizedList(new ArrayList<>());
                ctx.total = liveCases.size() * groups.size();
                updateRunProgress(run.getId(), ctx.total);

                var outcome = groupExecutor.runGroups(new RetrievalEvalGroupExecutor.GroupRunInput(
                        run, groups, liveCases, ks, includeJudge, deprecated, violations,
                        caseById, uid, dept, role, ctx.cancelled, ctx.done));
                var finished = reportAssembler.finish(new RetrievalEvalFinishInput(
                        run.getId(), start, ctx.cancelled.get(), ctx.done.get(),
                        ctx.total, outcome, revalidated, caseEntities, caseById, ks));
                if (finished.run() == null){ return; }
                runMapper.updateById(finished.run());

                gateService.evaluateAndStore(finished.run());
                notifier.notifyOutcome(finished.run(), finished.bestMetrics());
                log.info("[Eval] 运行 {} 结束：status={} {}/{} elapsed={}ms",
                        run.getId(), finished.run().getStatus(), ctx.done.get(), ctx.total,
                        finished.run().getElapsedMs());
            } catch (Exception e) {
                log.warn("[FAIL-LOUD] 检索评估运行 {} 异常: {}", run.getId(), e.getMessage(), e);
                failRun(run.getId(), "执行异常：" + trim(String.valueOf(e.getMessage()), 300));
            } finally {
                active.remove(run.getId());
                notifier.publishDone(run.getId());
            }
        });
    }

    /** 取消：置标记，runGroup 在每题之间检查并停止。 */
    public boolean cancel(String runId) {
        Ctx ctx = active.get(runId);
        if (ctx == null){ return false; }
        ctx.cancelled.set(true);
        return true;
    }

    /** 自动体检补落逐题结果：体检只产报告，没走异步运行管线，运行行落库后补写才能参与前后对比。 */
    public void persistAutoResults(RetrievalEvalRun run, List<RetrievalEvalCase> cases,
                                   RetrievalEvaluationService.GroupResult group) {
        if (run == null || group == null || cases == null || cases.isEmpty()){ return; }
        Map<String, RetrievalEvalCase> caseById = new HashMap<>();
        for (RetrievalEvalCase c : cases){ caseById.put(c.getId(), c); }
        Ctx ctx = new Ctx(run.getCreatedBy() == null ? RequestUser.SYSTEM : run.getCreatedBy());
        for (var c : group.cases()) {
            casePersister.persist(run, group.params(), c, caseById, ctx.done);
        }
    }

    /** 进度（活动运行读内存；已结束读 done 字段）。 */
    public Map<String, Object> progress(String runId) {
        Map<String, Object> out = new LinkedHashMap<>();
        Ctx ctx = active.get(runId);
        if (ctx != null) {
            out.put("running", true);
            out.put("done", ctx.done.get());
            out.put("total", ctx.total);
        } else {
            RetrievalEvalRun run = runMapper.selectById(runId);
            out.put("running", run != null && "running".equals(run.getStatus()));
            out.put("done", run == null || run.getDone() == null ? 0 : run.getDone());
            out.put("total", run == null || run.getTotal() == null ? 0 : run.getTotal());
        }
        return out;
    }

    private void updateRunProgress(String runId, int total) {
        try {
            RetrievalEvalRun run = runMapper.selectById(runId);
            if (run == null){ return; }
            run.setTotal(total);
            run.setDone(0);
            runMapper.updateById(run);
        } catch (Exception ignored) {
        }
    }

    private void failRun(String runId, String error) {
        try {
            RetrievalEvalRun run = runMapper.selectById(runId);
            if (run == null){ return; }
            run.setStatus("failed");
            run.setError(trim(error, 900));
            run.setFinishedAt(LocalDateTime.now());
            runMapper.updateById(run);
        } catch (Exception e) {
            log.warn("[FAIL-LOUD] 检索评估失败收口失败 run={}: {}", runId, e.getMessage());
        }
    }

    /** P3：当前库级检索配置指纹（自动体检报告与看板对比共用）。 */
    public String configFingerprint(String scopeKbId) {
        return notifier.configFingerprint(scopeKbId);
    }

    /** P3-3：把门禁判定委托给独立服务（RunService 不再增加依赖，避免 FanOut 触顶）。 */
    public Map<String, Object> evaluateGate(RetrievalEvalRun run) {
        return gateService.evaluateAndStore(run);
    }

    /** P3：下滑通知带库名、评估集版本与 runId，点击通知直达运行详情。 */
    public void notifyDecline(RetrievalEvalSet set, RetrievalEvalRun run, Map<String, Object> report) {
        notifier.notifyDecline(set, run, report);
    }

    public static List<String> parseIds(String json) {
        if (json == null || json.isBlank()){ return List.of(); }
        try {
            return JSON.parseArray(json).toJavaList(String.class);
        } catch (Exception e) {
            return List.of();
        }
    }

    private static String trim(String s, int max) {
        if (s == null){ return null; }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
