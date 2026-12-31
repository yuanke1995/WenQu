package com.wenqu.ai.quota;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import com.wenqu.ai.mapper.QuotaCounterMapper;
import com.wenqu.ai.run.RunPrincipal;
import com.wenqu.ai.util.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 配额计数行：并发 / 挂起 / 子轮的原子占位、释放与对账。
 *
 * <p>顶层 Run 占「租户聚合 + 主体」两行；子轮（{@code parentRunId != null}）不占主体，只占
 * 「租户聚合 + 单父轮」；挂起（WAITING_HUMAN）占「租户聚合 + 主体」的 {@code suspended.run}。
 * 单层上限 {@code <=0} 表示不限（仍记账，供视图与对账）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QuotaCounterService {

    public static final String TYPE_TENANT = "tenant";
    public static final String TYPE_PARENT_RUN = "parent_run";

    private final QuotaCounterMapper mapper;
    private final QuotaPolicyResolver policyResolver;

    /** 建轮占位：返回 false=超限（调用方转 429）。 */
    public boolean acquireRun(String tenantId, RunPrincipal principal, String parentRunId) {
        int tenantLimit = effectiveRunLimit(QuotaDimension.CONCURRENCY_RUN, TYPE_TENANT, tenantId, tenantId);
        if (!acquireOne(tenantId, TYPE_TENANT, tenantId, QuotaDimension.CONCURRENCY_RUN, tenantLimit)) {
            return false;
        }
        boolean ok;
        if (parentRunId != null && !parentRunId.isBlank()) {
            int childLimit = policyResolver.childMaxPerParent();
            ok = acquireOne(tenantId, TYPE_PARENT_RUN, parentRunId, QuotaDimension.CONCURRENCY_CHILD, childLimit);
        } else {
            int subjectLimit = effectiveRunLimit(QuotaDimension.CONCURRENCY_RUN,
                    principal.type(), principal.id(), tenantId);
            ok = acquireOne(tenantId, principal.type(), principal.id(), QuotaDimension.CONCURRENCY_RUN, subjectLimit);
        }
        if (!ok) {
            mapper.release(tenantId, TYPE_TENANT, tenantId, QuotaDimension.CONCURRENCY_RUN);
        }
        return ok;
    }

    /** 释放并发占位（顶层 / 子轮自动判定）。 */
    public void releaseRun(String tenantId, RunPrincipal principal, String parentRunId) {
        releaseOne(tenantId, TYPE_TENANT, tenantId, QuotaDimension.CONCURRENCY_RUN);
        if (parentRunId != null && !parentRunId.isBlank()) {
            releaseOne(tenantId, TYPE_PARENT_RUN, parentRunId, QuotaDimension.CONCURRENCY_CHILD);
        } else {
            releaseOne(tenantId, principal.type(), principal.id(), QuotaDimension.CONCURRENCY_RUN);
        }
    }

    /** 挂起复活：不检查上限，仅补记并发占位（与终态释放口径一致，最坏并发由挂起上限封顶）。 */
    public void reacquireRun(String tenantId, RunPrincipal principal, String parentRunId) {
        mapper.ensureRow(tenantId, TYPE_TENANT, tenantId, QuotaDimension.CONCURRENCY_RUN);
        mapper.increment(tenantId, TYPE_TENANT, tenantId, QuotaDimension.CONCURRENCY_RUN);
        if (parentRunId != null && !parentRunId.isBlank()) {
            mapper.ensureRow(tenantId, TYPE_PARENT_RUN, parentRunId, QuotaDimension.CONCURRENCY_CHILD);
            mapper.increment(tenantId, TYPE_PARENT_RUN, parentRunId, QuotaDimension.CONCURRENCY_CHILD);
        } else {
            mapper.ensureRow(tenantId, principal.type(), principal.id(), QuotaDimension.CONCURRENCY_RUN);
            mapper.increment(tenantId, principal.type(), principal.id(), QuotaDimension.CONCURRENCY_RUN);
        }
    }

    /** 进入挂起：占挂起配额；返回 false=挂起配额已满（调用方 fail-closed 拒绝挂起）。 */
    public boolean acquireSuspended(String tenantId, RunPrincipal principal) {
        int tenantLimit = effectiveRunLimit(QuotaDimension.SUSPENDED_RUN, TYPE_TENANT, tenantId, tenantId);
        if (!acquireOne(tenantId, TYPE_TENANT, tenantId, QuotaDimension.SUSPENDED_RUN, tenantLimit)) {
            return false;
        }
        int subjectLimit = effectiveRunLimit(QuotaDimension.SUSPENDED_RUN, principal.type(), principal.id(), tenantId);
        if (!acquireOne(tenantId, principal.type(), principal.id(), QuotaDimension.SUSPENDED_RUN, subjectLimit)) {
            mapper.release(tenantId, TYPE_TENANT, tenantId, QuotaDimension.SUSPENDED_RUN);
            return false;
        }
        return true;
    }

    /** 释放挂起配额（作答 / 停止 / 终态）。 */
    public void releaseSuspended(String tenantId, RunPrincipal principal) {
        releaseOne(tenantId, TYPE_TENANT, tenantId, QuotaDimension.SUSPENDED_RUN);
        releaseOne(tenantId, principal.type(), principal.id(), QuotaDimension.SUSPENDED_RUN);
    }

    /** 工作流运行占位（concurrency.workflow）：租户聚合 + 主体（api_key / user / system:workflow）。 */
    public boolean acquireWorkflow(String tenantId, String triggeredBy, String apiKeyId) {
        String tenant = workflowTenant(tenantId);
        RunPrincipal principal = workflowPrincipal(triggeredBy, apiKeyId);
        int tenantLimit = effectiveRunLimit(QuotaDimension.CONCURRENCY_WORKFLOW, TYPE_TENANT, tenant, tenant);
        if (!acquireOne(tenant, TYPE_TENANT, tenant, QuotaDimension.CONCURRENCY_WORKFLOW, tenantLimit)) {
            return false;
        }
        int subjectLimit = effectiveRunLimit(QuotaDimension.CONCURRENCY_WORKFLOW,
                principal.type(), principal.id(), tenant);
        if (!acquireOne(tenant, principal.type(), principal.id(), QuotaDimension.CONCURRENCY_WORKFLOW, subjectLimit)) {
            mapper.release(tenant, TYPE_TENANT, tenant, QuotaDimension.CONCURRENCY_WORKFLOW);
            return false;
        }
        return true;
    }

    /** 工作流运行终态释放（concurrency.workflow）。 */
    public void releaseWorkflow(String tenantId, String triggeredBy, String apiKeyId) {
        String tenant = workflowTenant(tenantId);
        RunPrincipal principal = workflowPrincipal(triggeredBy, apiKeyId);
        releaseOne(tenant, TYPE_TENANT, tenant, QuotaDimension.CONCURRENCY_WORKFLOW);
        releaseOne(tenant, principal.type(), principal.id(), QuotaDimension.CONCURRENCY_WORKFLOW);
    }

    private static String workflowTenant(String tenantId) {
        if (tenantId != null && !tenantId.isBlank()) {
            return tenantId;
        }
        String t = TenantContext.current();
        return t == null || t.isBlank() ? TenantContext.DEFAULT_TENANT : t;
    }

    private static RunPrincipal workflowPrincipal(String triggeredBy, String apiKeyId) {
        if (apiKeyId != null && !apiKeyId.isBlank()) {
            return RunPrincipal.apiKey(apiKeyId);
        }
        if (triggeredBy != null && !triggeredBy.isBlank()) {
            return RunPrincipal.user(triggeredBy);
        }
        return RunPrincipal.system("workflow");
    }

    /** 当前占用（视图 / 自检用）。 */
    public int used(String tenantId, String subjectType, String subjectId, String dimension) {
        Integer v = mapper.findUsed(tenantId, subjectType, subjectId, dimension);
        return v == null ? 0 : v;
    }

    private int effectiveRunLimit(String dimension, String subjectType, String subjectId, String tenantId) {
        int platform = policyResolver.platformRunLimit(dimension, subjectType);
        return policyResolver.effectiveRun(dimension, subjectType, subjectId, tenantId, platform).limit();
    }

    private boolean acquireOne(String tenantId, String type, String id, String dimension, int limit) {
        mapper.ensureRow(tenantId, type, id, dimension);
        if (limit <= 0) {
            mapper.increment(tenantId, type, id, dimension);
            return true;
        }
        return mapper.tryIncrement(tenantId, type, id, dimension, limit) > 0;
    }

    private void releaseOne(String tenantId, String type, String id, String dimension) {
        mapper.release(tenantId, type, id, dimension);
    }

    /**
     * 对账：以 {@code c_ai_run} 真实活跃数覆盖计数行（启动 + 每 60 秒；跨租户）。
     * 消化进程崩溃、发布窗口与手工改库造成的漂移。
     */
    public void reconcile() {
        TenantContext.asPlatform(() -> {
            Map<String, Map<Key, Integer>> expected = buildExpected();
            for (Map.Entry<String, Map<Key, Integer>> e : expected.entrySet()) {
                applyDimension(e.getKey(), e.getValue());
            }
            return null;
        });
    }

    private Map<String, Map<Key, Integer>> buildExpected() {
        Map<String, Map<Key, Integer>> expected = new HashMap<>();
        Map<Key, Integer> concurrency = new HashMap<>();
        Map<String, Integer> tenantTotals = new HashMap<>();
        for (Map<String, Object> row : mapper.activeTopLevelGroups()) {
            String tenant = str(row.get("t"));
            String type = str(row.get("st"));
            String id = str(row.get("si"));
            int cnt = num(row.get("cnt"));
            concurrency.put(new Key(tenant, type, id), cnt);
            tenantTotals.merge(tenant, cnt, Integer::sum);
        }
        Map<Key, Integer> child = new HashMap<>();
        for (Map<String, Object> row : mapper.activeChildGroups()) {
            String tenant = str(row.get("t"));
            String parent = str(row.get("si"));
            int cnt = num(row.get("cnt"));
            child.put(new Key(tenant, TYPE_PARENT_RUN, parent), cnt);
            tenantTotals.merge(tenant, cnt, Integer::sum);
        }
        for (Map.Entry<String, Integer> e : tenantTotals.entrySet()) {
            concurrency.put(new Key(e.getKey(), TYPE_TENANT, e.getKey()), e.getValue());
        }
        expected.put(QuotaDimension.CONCURRENCY_RUN, concurrency);
        expected.put(QuotaDimension.CONCURRENCY_CHILD, child);

        Map<Key, Integer> suspended = new HashMap<>();
        Map<String, Integer> suspendedTotals = new HashMap<>();
        for (Map<String, Object> row : mapper.waitingGroups()) {
            String tenant = str(row.get("t"));
            String type = str(row.get("st"));
            String id = str(row.get("si"));
            int cnt = num(row.get("cnt"));
            suspended.put(new Key(tenant, type, id), cnt);
            suspendedTotals.merge(tenant, cnt, Integer::sum);
        }
        for (Map.Entry<String, Integer> e : suspendedTotals.entrySet()) {
            suspended.put(new Key(e.getKey(), TYPE_TENANT, e.getKey()), e.getValue());
        }
        expected.put(QuotaDimension.SUSPENDED_RUN, suspended);

        // 工作流运行并发（concurrency.workflow）：按 c_ai_workflow_run 活跃行映射（租户 + 主体）
        Map<Key, Integer> workflow = new HashMap<>();
        Map<String, Integer> workflowTotals = new HashMap<>();
        for (Map<String, Object> row : mapper.activeWorkflowGroups()) {
            String tenant = str(row.get("t"));
            String type = str(row.get("st"));
            String id = str(row.get("si"));
            int cnt = num(row.get("cnt"));
            if (type.isEmpty() || id.isEmpty()) {
                continue;
            }
            workflow.put(new Key(tenant, type, id), cnt);
            workflowTotals.merge(tenant, cnt, Integer::sum);
        }
        for (Map.Entry<String, Integer> e : workflowTotals.entrySet()) {
            workflow.put(new Key(e.getKey(), TYPE_TENANT, e.getKey()), e.getValue());
        }
        expected.put(QuotaDimension.CONCURRENCY_WORKFLOW, workflow);
        return expected;
    }

    private void applyDimension(String dimension, Map<Key, Integer> expected) {
        Set<Key> seen = new HashSet<>();
        int fixed = 0;
        for (Map<String, Object> row : mapper.listAllByDimension(dimension)) {
            Key key = new Key(str(row.get("t")), str(row.get("st")), str(row.get("si")));
            int oldUsed = num(row.get("used"));
            int want = expected.getOrDefault(key, 0);
            seen.add(key);
            if (oldUsed != want) {
                mapper.upsertUsed(key.tenant(), key.type(), key.id(), dimension, want);
                fixed++;
            }
        }
        for (Map.Entry<Key, Integer> e : expected.entrySet()) {
            if (!seen.contains(e.getKey())) {
                mapper.upsertUsed(e.getKey().tenant(), e.getKey().type(), e.getKey().id(),
                        dimension, e.getValue());
                fixed++;
            }
        }
        if (fixed > 0) {
            log.info("[QUOTA] 对账修正 dimension={} rows={}", dimension, fixed);
        }
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static int num(Object o) {
        return o instanceof Number n ? n.intValue() : 0;
    }

    private record Key(String tenant, String type, String id) {
    }
}
