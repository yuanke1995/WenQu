package com.wenqu.ai.service.quota;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import com.wenqu.ai.mapper.ApiKeyMapper;
import com.wenqu.ai.mapper.OpenApiCallStatMapper;
import com.wenqu.ai.model.ApiKey;
import com.wenqu.ai.vo.quota.QuotaDenialDayVo;
import com.wenqu.ai.vo.quota.QuotaDenialOverviewVo;
import com.wenqu.ai.vo.quota.QuotaDenialSummaryVo;
import com.wenqu.ai.vo.quota.QuotaDenialVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 429 拒绝统计：近 7 天总数、按维度归因、近 N 天明细（来源 v1 调用台账，无 Key 时为 0）。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QuotaDenialStatsService {

    private final ApiKeyMapper apiKeyMapper;
    private final OpenApiCallStatMapper callStatMapper;

    /** 429 拒绝明细（近 N 天，默认 7；最长 30）：按本租户 API Key 调用台账聚合。 */
    public List<QuotaDenialVo> denials(int days) {
        List<QuotaDenialVo> out = new ArrayList<>();
        List<ApiKey> keys = apiKeyMapper.selectList(null);
        if (keys == null || keys.isEmpty()) {
            return out;
        }
        Map<String, String> names = new HashMap<>();
        List<String> keyIds = keyIdsOf(keys, names);
        keyIds.add("");
        LocalDate since = LocalDate.now().minusDays(days - 1L);
        for (Map<String, Object> row : callStatMapper.denials(keyIds, since)) {
            String keyId = str(row.get("k"));
            out.add(new QuotaDenialVo(str(row.get("d")), keyId,
                    keyId.isEmpty() ? "—" : names.getOrDefault(keyId, keyId),
                    str(row.get("e")), str(row.get("r")), num(row.get("calls"))));
        }
        return out;
    }

    /** 近 7 天 429 拒绝总数。 */
    public long denied7d() {
        try {
            List<String> keyIds = tenantKeyIds();
            if (keyIds.isEmpty()) {
                return 0L;
            }
            long denied = 0L;
            for (Map<String, Object> row : callStatMapper.statuses(keyIds, LocalDate.now().minusDays(7))) {
                if (row.get("s") instanceof Number s && s.intValue() == 429) {
                    denied += num(row.get("calls"));
                }
            }
            return denied;
        } catch (Exception e) {
            log.debug("[QUOTA] 近 7 天拒绝统计失败（不影响总览）: {}", e.getMessage());
            return 0L;
        }
    }

    /** 429 拒绝详情页汇总：窗口总数 / 今日与主维度 / 受影响主体 / 按日柱状序列（含 0 值日）。 */
    public QuotaDenialOverviewVo overview(int days) {
        int span = Math.max(1, Math.min(30, days <= 0 ? 7 : days));
        List<QuotaDenialVo> rows = denials(span);
        String todayStr = LocalDate.now().toString();
        Map<String, Long> byDay = new LinkedHashMap<>();
        for (int i = span - 1; i >= 0; i--) {
            byDay.put(LocalDate.now().minusDays(i).toString(), 0L);
        }
        Map<String, Long> todayByDim = new HashMap<>();
        Map<String, Long> bySubject = new HashMap<>();
        long total = 0L;
        for (QuotaDenialVo r : rows) {
            total += r.calls();
            byDay.merge(r.day(), r.calls(), Long::sum);
            if (todayStr.equals(r.day())) {
                todayByDim.merge(dimensionOf(r.reason()), r.calls(), Long::sum);
            }
            if (r.apiKeyId() != null && !r.apiKeyId().isBlank()) {
                bySubject.merge(r.apiKeyName(), r.calls(), Long::sum);
            }
        }
        List<QuotaDenialDayVo> daily = new ArrayList<>();
        for (Map.Entry<String, Long> e : byDay.entrySet()) {
            daily.add(new QuotaDenialDayVo(e.getKey(), e.getValue()));
        }
        String todayTop = topKey(todayByDim);
        String topSubject = topKey(bySubject);
        return new QuotaDenialOverviewVo(span, total, byDay.getOrDefault(todayStr, 0L), todayTop,
                bySubject.size(), topSubject, topSubject == null ? 0L : bySubject.get(topSubject), daily);
    }

    private static String dimensionOf(String reason) {
        if (reason == null) {
            return "other";
        }
        return reason.startsWith("rate_limited:") && reason.length() > "rate_limited:".length()
                ? reason.substring("rate_limited:".length()) : "other";
    }

    private static String topKey(Map<String, Long> counts) {
        String best = null;
        long bestCount = -1L;
        for (Map.Entry<String, Long> e : counts.entrySet()) {
            if (e.getValue() > bestCount) {
                best = e.getKey();
                bestCount = e.getValue();
            }
        }
        return best;
    }

    /** 近 7 天 429 拒绝按维度归因。 */
    public List<QuotaDenialSummaryVo> deniedByDimension() {
        try {
            List<String> keyIds = tenantKeyIds();
            if (keyIds.isEmpty()) {
                return List.of();
            }
            Map<String, Long> byDim = new LinkedHashMap<>();
            for (Map<String, Object> row : callStatMapper.denialReasons(keyIds, LocalDate.now().minusDays(7))) {
                byDim.merge(dimensionOf(str(row.get("r"))), (long) num(row.get("calls")), Long::sum);
            }
            List<QuotaDenialSummaryVo> out = new ArrayList<>();
            for (Map.Entry<String, Long> e : byDim.entrySet()) {
                out.add(new QuotaDenialSummaryVo(e.getKey(), e.getValue()));
            }
            out.sort(Comparator.comparingLong(QuotaDenialSummaryVo::count).reversed());
            return out;
        } catch (Exception e) {
            log.debug("[QUOTA] 429 按维度归因失败（不影响总览）: {}", e.getMessage());
            return List.of();
        }
    }

    /** 本租户全部 Key ID + 空串（非 Key 来源），供台账查询。 */
    private List<String> tenantKeyIds() {
        List<ApiKey> keys = apiKeyMapper.selectList(null);
        if (keys == null || keys.isEmpty()) {
            return List.of();
        }
        List<String> keyIds = keyIdsOf(keys, new HashMap<>());
        keyIds.add("");
        return keyIds;
    }

    private static List<String> keyIdsOf(List<ApiKey> keys, Map<String, String> names) {
        List<String> keyIds = new ArrayList<>();
        for (ApiKey k : keys) {
            keyIds.add(k.getId());
            names.put(k.getId(), k.getName() == null ? k.getId() : k.getName());
        }
        return keyIds;
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static int num(Object o) {
        return o instanceof Number n ? n.intValue() : 0;
    }
}
