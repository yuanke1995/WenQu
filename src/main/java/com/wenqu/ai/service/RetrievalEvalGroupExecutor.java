package com.wenqu.ai.service;

import com.wenqu.ai.model.RetrievalEvalCase;
import com.wenqu.ai.model.RetrievalEvalRun;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 检索评估参数组并发执行协作者：固定大小线程池跑各参数组，带超时回收、取消检查与逐题落库回调。
 *
 * <p>从 {@link RetrievalEvalRunner} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RetrievalEvalGroupExecutor {

    private final RetrievalEvaluationService evaluationService;
    private final ConfigService configService;
    private final RetrievalEvalCasePersister casePersister;

    private final ExecutorService pool = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "retrieval-eval-run");
        t.setDaemon(true);
        return t;
    });

    /** 单个参数组的执行结果。 */
    public record GroupExec(String name, String mode,
                            RetrievalEvaluationService.EvalParams params,
                            RetrievalEvaluationService.GroupResult result,
                            long elapsedMs, Double judgeScore, boolean timedOut, String error) {
    }

    /** 全部参数组的回收结果：执行结果清单与超时组名清单。 */
    public record GroupRunOutcome(List<GroupExec> execs, List<String> timedOut) {}

    /** 提交顶层运行任务到线程池。 */
    public void submit(Runnable task) {
        pool.submit(task);
    }

    /** 提交并回收全部参数组任务，返回执行结果与超时组名。 */
    public GroupRunOutcome runGroups(RetrievalEvalRun run,
                                     List<RetrievalEvaluationService.EvalParams> groups,
                                     List<RetrievalEvaluationService.EvalCase> liveCases,
                                     List<Integer> ks, boolean includeJudge, Set<String> deprecated,
                                     List<String> violations, Map<String, RetrievalEvalCase> caseById,
                                     String uid, String dept, String role,
                                     AtomicBoolean cancelled, AtomicInteger done) {
        List<Future<GroupExec>> futures = new ArrayList<>();
        for (int i = 0; i < groups.size(); i++) {
            RetrievalEvaluationService.EvalParams g = groups.get(i);
            boolean judgeThis = includeJudge && i == 0;
            futures.add(submitGroup(run, g, judgeThis, liveCases, ks, deprecated, violations, caseById,
                    uid, dept, role, cancelled, done));
        }
        List<GroupExec> execs = new ArrayList<>();
        List<String> timedOut = new ArrayList<>();
        long timeoutMs = 60_000L + liveCases.size() * 3_000L;
        collectGroups(futures, groups, timeoutMs, execs, timedOut);
        return new GroupRunOutcome(execs, timedOut);
    }

    /** 提交单个参数组的后台执行任务（独立线程身份/配置覆盖，finally 清理）。 */
    private Future<GroupExec> submitGroup(RetrievalEvalRun run, RetrievalEvaluationService.EvalParams g,
                                          boolean judgeThis,
                                          List<RetrievalEvaluationService.EvalCase> liveCases,
                                          List<Integer> ks, Set<String> deprecated, List<String> violations,
                                          Map<String, RetrievalEvalCase> caseById,
                                          String uid, String dept, String role,
                                          AtomicBoolean cancelled, AtomicInteger done) {
        return pool.submit(() -> runGroupTask(run, g, judgeThis, liveCases, ks, deprecated, violations,
                caseById, uid, dept, role, cancelled, done));
    }

    /** 单个参数组的执行体：跑 group、可选跑充分性评判、捕获异常成 GroupExec。 */
    private GroupExec runGroupTask(RetrievalEvalRun run, RetrievalEvaluationService.EvalParams g,
                                   boolean judgeThis,
                                   List<RetrievalEvaluationService.EvalCase> liveCases,
                                   List<Integer> ks, Set<String> deprecated, List<String> violations,
                                   Map<String, RetrievalEvalCase> caseById,
                                   String uid, String dept, String role,
                                   AtomicBoolean cancelled, AtomicInteger done) {
        long t0 = System.currentTimeMillis();
        try {
            RequestUser.set(uid, dept, role);
            configService.putOverrides(g.toOverrides());
            RetrievalEvaluationService.GroupResult result = evaluationService.runGroup(
                    g, liveCases, ks, deprecated, violations, cancelled::get,
                    c -> casePersister.persist(run, g, c, caseById, done),
                    RetrievalEvalRunner.scopeKbIds(run));
            Double judgeScore = judgeThis ? judgeCoverage(liveCases) : null;
            return new GroupExec(g.name(), g.mode(), g, result,
                    System.currentTimeMillis() - t0, judgeScore, false, null);
        } catch (Exception e) {
            return new GroupExec(g.name(), g.mode(), g, null,
                    System.currentTimeMillis() - t0, null, false, trim(String.valueOf(e.getMessage()), 300));
        } finally {
            configService.clearOverride();
            RequestUser.clear();
        }
    }

    /** 充分性评判：失败只记 debug，不影响运行。 */
    private Double judgeCoverage(List<RetrievalEvaluationService.EvalCase> liveCases) {
        try {
            return evaluationService.judgeCoverage(liveCases);
        } catch (Exception e) {
            log.debug("[Eval] 充分性评判失败（不影响运行）: {}", e.getMessage());
            return null;
        }
    }

    /** 按提交顺序回收各参数组结果，处理超时与失败。 */
    private void collectGroups(List<Future<GroupExec>> futures,
                               List<RetrievalEvaluationService.EvalParams> groups,
                               long timeoutMs, List<GroupExec> execs, List<String> timedOut) {
        for (int i = 0; i < futures.size(); i++) {
            String name = groups.get(i).name();
            try {
                execs.add(futures.get(i).get(timeoutMs, TimeUnit.MILLISECONDS));
            } catch (TimeoutException e) {
                futures.get(i).cancel(true);
                timedOut.add(name);
                execs.add(new GroupExec(name, groups.get(i).mode(), groups.get(i), null,
                        timeoutMs, null, true, "参数组超时"));
                log.warn("[Eval] 参数组[{}]评估超时({}ms)，已取消", name, timeoutMs);
            } catch (Exception e) {
                execs.add(new GroupExec(name, groups.get(i).mode(), groups.get(i), null,
                        0, null, false, "评估失败：" + trim(String.valueOf(e.getMessage()), 200)));
            }
        }
    }

    private static String trim(String s, int max) {
        if (s == null){ return null; }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
