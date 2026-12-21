package com.wenqu.ai.service.provider;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import com.wenqu.ai.mapper.UsageLogMapper;
import com.wenqu.ai.model.ModelInfo;
import com.wenqu.ai.model.Provider;
import com.wenqu.ai.service.model.ModelQuotaService;
import com.wenqu.ai.service.model.ModelRegistryService;
import com.wenqu.ai.vo.provider.ProviderMatrixEntryVo;
import com.wenqu.ai.vo.provider.ProviderMatrixGroupVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 供应商维度的用量与跨供应商矩阵（模型供应商页二期）。
 *
 * <h3>为什么单独一个服务</h3>
 * 「近 7 天调用」与「模型矩阵」都要拿台账聚合，与个人用量统计（{@link UsageStatsService}）
 * 同一数据源：直接读 c_ai_usage_log，不另记一份。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProviderUsageService {

    /** 列表卡片与矩阵的用量窗口（天） */
    public static final int WINDOW_DAYS = 7;

    private final UsageLogMapper usageLogMapper;
    private final ModelRegistryService registry;

    /** ref（providerId/modelId）→ 近 7 天 {calls, prompt, completion}；一次查询全供应商共用 */
    private record RefUsage(long calls, long prompt, long completion) {
    }

    /**
     * 近 7 天按模型引用的用量（台账不可读时返回空表：用量列显示为空，而不是整页报错——
     * 供应商管理不依赖统计侧）。
     */
    private Map<String, RefUsage> usageByRef() {
        Map<String, RefUsage> out = new HashMap<>();
        try {
            for (Map<String, Object> row : usageLogMapper.statModelUsageSince(
                    LocalDateTime.now().minusDays(WINDOW_DAYS))) {
                String model = row.get("model") == null ? "" : String.valueOf(row.get("model"));
                if (model.isBlank()){ continue; }
                out.put(model, new RefUsage(num(row.get("calls")), num(row.get("p")), num(row.get("c"))));
            }
        } catch (Exception e) {
            log.warn("[ProviderUsage] 台账聚合失败（用量列按空处理）: {}", e.getMessage());
        }
        return out;
    }

    /** 各供应商近 7 天调用数（providerId → calls），供列表 VO 拼装。 */
    public Map<String, Long> callsByProvider() {
        Map<String, RefUsage> usage = usageByRef();
        Map<String, Long> out = new LinkedHashMap<>();
        for (Map.Entry<String, RefUsage> e : usage.entrySet()) {
            int slash = e.getKey().indexOf('/');
            if (slash <= 0){ continue; }
            out.merge(e.getKey().substring(0, slash), e.getValue().calls(), Long::sum);
        }
        return out;
    }

    /** 给供应商列表行追加 {@code usage7d:{calls}}。按行的 providerId 归组其下模型引用。 */
    public void enrich(List<Map<String, Object>> rows) {
        Map<String, RefUsage> usage = usageByRef();
        for (Map<String, Object> row : rows) {
            String pid = String.valueOf(row.get("id"));
            long calls = 0;
            for (Map.Entry<String, RefUsage> e : usage.entrySet()) {
                if (!e.getKey().startsWith(pid + "/")){ continue; }
                calls += e.getValue().calls();
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("calls", calls);
            row.put("usage7d", m);
        }
    }

    /**
     * 模型矩阵：同一裸模型名跨供应商的同源登记分组（请求者可见范围内）。
     * 返回按「同源家数由多到少」排序的分组清单，每组带逐家对比行。
     */
    public List<ProviderMatrixGroupVo> matrix(String uid, String role) {
        Map<String, RefUsage> usage = usageByRef();
        Map<String, List<ProviderMatrixEntryVo>> groups = new LinkedHashMap<>();
        for (Provider p : registry.visibleProviders(uid, role)) {
            for (ModelInfo mi : registry.modelsOf(p.getId())) {
                String ref = p.getId() + "/" + mi.getModelId();
                RefUsage u = usage.get(ref);
                groups.computeIfAbsent(mi.getModelId(), k -> new ArrayList<>()).add(new ProviderMatrixEntryVo(
                        p.getId(),
                        p.getName(),
                        ref,
                        mi.getModelType(),
                        mi.getDisplayName(),
                        mi.getContextWindow(),
                        !Integer.valueOf(0).equals(mi.getEnabled()),
                        !Integer.valueOf(0).equals(p.getEnabled()),
                        ModelQuotaService.isBlocked(p),
                        p.getVerifyStatus(),
                        p.getLastVerifyMs(),
                        u == null ? 0 : u.calls()));
            }
        }
        List<ProviderMatrixGroupVo> out = new ArrayList<>();
        for (Map.Entry<String, List<ProviderMatrixEntryVo>> e : groups.entrySet()) {
            out.add(new ProviderMatrixGroupVo(e.getKey(), e.getValue()));
        }
        // 同源家数多的在前（矩阵的主价值是备份缺口），同数按模型名
        out.sort(Comparator
                .comparingInt((ProviderMatrixGroupVo g) -> g.entries().size()).reversed()
                .thenComparing(ProviderMatrixGroupVo::modelId));
        return out;
    }

    private static long num(Object o) {
        return o instanceof Number n ? n.longValue() : 0L;
    }
}
