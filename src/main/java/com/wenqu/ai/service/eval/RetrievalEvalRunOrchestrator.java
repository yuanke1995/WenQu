package com.wenqu.ai.service.eval;

import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.User;
import com.wenqu.ai.service.eval.RetrievalEvaluationService.EvalCase;
import com.wenqu.ai.service.eval.RetrievalEvaluationService.EvalParams;
import com.wenqu.ai.service.eval.RetrievalEvaluationService.EvalResult;
import com.wenqu.ai.service.eval.RetrievalEvaluationService.GroupResult;
import com.wenqu.ai.service.eval.RetrievalEvaluationService.Revalidated;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.user.UserRoleService;

/**
 * 批量检索评估的运行编排：评测身份装载、并发参数组、超时收口与结果汇总。
 *
 * <p>从 {@link RetrievalEvaluationService} 拆出，保持线程池与 ThreadLocal 清理纪律。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
class RetrievalEvalRunOrchestrator {

    private final RetrievalEvalEngine engine;
    private final RetrievalEvalCatalogSupport catalogSupport;
    private final RetrievalEvalPool pool;
    private final ConfigService configService;
    private final UserMapper userMapper;
    private final UserRoleService userRoleService;

    private record EvalIdentity(String dept, String role) {
    }

    EvalResult run(List<EvalCase> cases, List<EvalParams> groups, List<Integer> kList) {
        return run(cases, groups, kList, RequestUser.uid(), null);
    }

    /**
     * scopeKbIds 与生产检索同语义：null=全库探索，空集合=无可见库，非空集合=限定知识库。
     * 只透传给检索层，不改变评估集期望块集合；期望块越界由评估集生成阶段负责。
     */
    EvalResult run(List<EvalCase> cases, List<EvalParams> groups, List<Integer> kList, String asUid,
                   Collection<String> scopeKbIds) {
        long start = System.currentTimeMillis();
        final String evalUid = (asUid == null || asUid.isBlank()) ? RequestUser.SYSTEM : asUid;
        EvalIdentity identity = resolveIdentity(evalUid);
        List<Integer> ks = resolveKs(kList);
        List<EvalParams> gs = resolveGroups(groups);
        Revalidated revalidated = catalogSupport.revalidateExpected(cases);
        final List<EvalCase> liveCases = revalidated.cases();
        if (revalidated.stale() > 0 || revalidated.skipped() > 0) {
            log.info("[Eval] 回放存活校验：失效期望标签剔除 {} 个，全失效跳过 {} 条 case（知识库有删除/重解析？）",
                    revalidated.stale(), revalidated.skipped());
        }
        Set<String> deprecatedIds = catalogSupport.loadDeprecatedKnowledgeIds();
        List<String> violations = Collections.synchronizedList(new ArrayList<>());
        List<Future<GroupResult>> futures = submitGroups(new SubmitGroupsInput(gs, liveCases, ks,
                deprecatedIds, violations, evalUid, identity, scopeKbIds));
        List<GroupResult> results = new ArrayList<>();
        List<String> timedOut = new ArrayList<>();
        // 超时按工作量估算：基础 60s + 每 case 3s 余量（multi 模式每 case 最多 3 路检索，关键词路最坏 800ms/路）
        long timeoutMs = 60_000L + liveCases.size() * 3_000L;
        collectResults(futures, gs, timeoutMs, results, timedOut);
        Map<String, Object> deprecatedCheck = Map.of(
                "ok", violations.isEmpty(),
                "violations", List.copyOf(violations));
        return new EvalResult(results, ks, deprecatedCheck, timedOut, System.currentTimeMillis() - start,
                revalidated.stale());
    }

    private EvalIdentity resolveIdentity(String evalUid) {
        if (RequestUser.SYSTEM.equals(evalUid)) {
            log.warn("[Eval] 评测身份为 SYSTEM：可见范围只含公开/内置库，私有库语料的期望块将全部被过滤（recall 恒 0）。"
                    + "HTTP 触发时自动取当前登录用户；定时体检无登录态，需另行指定评测身份");
            return new EvalIdentity(null, "user");
        }
        User u = userMapper.selectById(evalUid);
        String dept = u == null ? null : u.getDepartmentId();
        String role = u == null ? "user" : userRoleService.primaryRole(evalUid);
        return new EvalIdentity(dept, role);
    }

    private static List<Integer> resolveKs(List<Integer> kList) {
        return kList == null || kList.isEmpty() ? List.of(5, 10, 20) : kList.stream().distinct()
                .sorted().toList();
    }

    private static List<EvalParams> resolveGroups(List<EvalParams> groups) {
        return groups == null || groups.isEmpty()
                ? List.of(new EvalParams("当前配置", "normal", null, null, null, null, null, null, null, null))
                : groups;
    }

    private record SubmitGroupsInput(List<EvalParams> gs, List<EvalCase> liveCases,
                                     List<Integer> ks, Set<String> deprecatedIds,
                                     List<String> violations, String evalUid,
                                     EvalIdentity identity, Collection<String> scopeKbIds) {
    }

    private List<Future<GroupResult>> submitGroups(SubmitGroupsInput in) {
        List<EvalParams> gs = in.gs();
        List<EvalCase> liveCases = in.liveCases();
        List<Integer> ks = in.ks();
        Set<String> deprecatedIds = in.deprecatedIds();
        List<String> violations = in.violations();
        String evalUid = in.evalUid();
        EvalIdentity identity = in.identity();
        Collection<String> scopeKbIds = in.scopeKbIds();
        List<Future<GroupResult>> futures = new ArrayList<>();
        for (EvalParams g : gs) {
            futures.add(pool.executor().submit(() -> {
                try {
                    RequestUser.set(evalUid, identity.dept(), identity.role());
                    configService.putOverrides(g.toOverrides());
                    return engine.runGroup(new RetrievalEvalEngine.RunSpec(g, liveCases, ks,
                            deprecatedIds, violations, () -> false, null, scopeKbIds));
                } finally {
                    configService.clearOverride();
                    RequestUser.clear();
                }
            }));
        }
        return futures;
    }

    private void collectResults(List<Future<GroupResult>> futures, List<EvalParams> gs, long timeoutMs,
                                List<GroupResult> results, List<String> timedOut) {
        for (int i = 0; i < futures.size(); i++) {
            Future<GroupResult> f = futures.get(i);
            String name = gs.get(i).name();
            try {
                results.add(f.get(timeoutMs, TimeUnit.MILLISECONDS));
            } catch (TimeoutException e) {
                f.cancel(true); // 终止任务避免继续占用评估线程；任务 finally 仍会清理 ThreadLocal
                timedOut.add(name);
                log.warn("[Eval] 参数组[{}]评估超时({}ms)，已取消", name, timeoutMs);
            } catch (Exception e) {
                log.warn("[Eval] 参数组[{}]评估失败: {}", name, e.getMessage());
            }
        }
    }
}
