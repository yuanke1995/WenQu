package com.wenqu.ai.service.ops;

import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.mapper.UsageLogMapper;
import com.wenqu.ai.vo.ops.UsageStatsVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * 使用统计（个人用量）：以推理用量台账 <b>c_ai_usage_log</b> 为唯一数据源，
 * 按登录用户聚合出统计卡（累计/峰值 Token、最长聊天时长、连续天数）、Token 活动热力图、
 * 每日×模型趋势与模型用量占比。
 * <p>
 * 直接读助手消息的 tokens JSON 只覆盖主链路最后那一轮用量，与供应商
 * 账单差数倍（工具调用循环每轮都是真实请求，记忆提取/智能体分派等旁路调用同样烧 token）。
 * 所有推理请求在 {@link DynamicOpenAiChatModel} 出口统一记账，这里只读台账——
 * 于是「页面看到的数字 = 供应商账单里属于你的部分」。
 * <p>
 * 设计口径：
 * <ul>
 *   <li>统计卡为<b>全时段</b>口径；时间范围（近7日/近30日）只影响趋势图与模型用量；</li>
 *   <li>峰值 = 单日 token 总量的历史最大值；连续天数按「当天有用量」计；</li>
 *   <li>热力图返回近 365 天的稀疏日清单（无 token 的日期不返回），每日/每周/累计三种视图由前端派生；</li>
 *   <li>台账无模型（模型字段上线前回补的历史行）归入「未记录」桶。</li>
 * </ul>
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class UsageStatsService {

    /** 趋势图/占比里单独成线的最大模型数，超出者合并为「其他」 */
    private static final int MAX_MODELS = 6;
    private static final String OTHER_LABEL = "其他";
    /** 模型字段上线前的存量消息无模型记录，聚合时归入该桶（非异常数据） */
    private static final String UNKNOWN_LABEL = "未记录";
    /** 热力图窗口：近 365 天（含今天） */
    private static final int HEATMAP_DAYS = 365;

    private final MessageMapper messageMapper;
    private final UsageLogMapper usageLogMapper;

    /** 空结果（无真实用户身份时没有可归属的个人用量） */
    public static UsageStatsVo empty() {
        Map<String, Object> cards = new LinkedHashMap<>();
        cards.put("totalTokens", 0L);
        cards.put("peakDayTokens", 0L);
        cards.put("longestChatSeconds", 0L);
        cards.put("currentStreakDays", 0);
        cards.put("longestStreakDays", 0);
        return new UsageStatsVo(cards, List.of(),
                Map.of("days", List.of(), "series", List.of()), List.of(), List.of());
    }

    /**
     * 用途（台账 kind）的用户可读名。
     * <p>名字表放后端而不是前端抄一份：kind 是在记账出口写的，加一种用途时改这里编译器会提示，
     * 而前端那份映射漏改的表现是页面上裸出一个英文码，看着像数据坏了。
     * <p>认不出的 kind 原样透出（不并进「其他」）：新加的用途该被看见，而不是被一个兜底桶藏住。
     */
    static String kindLabel(String kind) {
        if (kind == null || kind.isBlank()){ return "对话问答"; }
        return switch (kind) {
            case "chat" -> "对话问答";
            case "subagent" -> "子智能体分支";
            case "compress" -> "对话历史压缩";
            case "citecheck" -> "引用一致性自检";
            case "memory" -> "长期记忆提取";
            case "eval" -> "智能体评测";
            default -> kind;
        };
    }

    /**
     * 个人用量统计。
     *
     * @param userId 登录用户 uid
     * @param range  时间范围（天）：7 或 30，其他值归一为 30
     */
    public UsageStatsVo usage(String userId, int range) {
        int r = range == 7 ? 7 : 30;
        LocalDate today = LocalDate.now();

        DailyAggregate dailyAgg = aggregateDaily(userId, today);

        // ---- 连续天数（活跃日 = 当天有推理用量） ----
        Set<LocalDate> activeDays = usageLogMapper.statActiveDates(userId).stream()
                .map(LocalDate::parse)
                .collect(Collectors.toCollection(TreeSet::new));
        int longestStreak = longestStreak(activeDays);
        int currentStreak = currentStreak(activeDays, today);

        // ---- 时间范围窗口：每日×模型 → 趋势序列 + 模型占比 ----
        List<Map<String, Object>> modelDaily =
                usageLogMapper.statModelDaily(userId, today.minusDays(r - 1L).atStartOfDay());
        List<LocalDate> days = new ArrayList<>();
        for (int i = r - 1; i >= 0; i--){ days.add(today.minusDays(i)); }
        Map<String, Map<LocalDate, Long>> byModel = groupByModel(modelDaily);
        Map<String, Object> trend = buildTrend(days, byModel);
        List<Map<String, Object>> models = buildModelShares(byModel);

        Long longestSeconds = messageMapper.statLongestSessionSeconds(userId);
        // ---- 按用途占比（近 N 日）：把"回答本身"与"为回答做的辅助调用"分开看 ----
        // 为什么值得单独一栏：这些开销在对话里没有对应对象（用户看不到一条消息等于它们），却常占总量
        // 两三成；有了这一栏，"我今天怎么花了这么多"才有可回答的形状，子智能体分支与脚本扇出的
        // 成本归属也查得到（不再只落在库里的 kind 列）。
        List<Map<String, Object>> kinds = buildKinds(userId, today, r);

        Map<String, Object> cards = new LinkedHashMap<>();
        cards.put("totalTokens", dailyAgg.totalTokens);
        cards.put("peakDayTokens", dailyAgg.peakDay);
        cards.put("longestChatSeconds", longestSeconds == null ? 0L : longestSeconds);
        cards.put("currentStreakDays", currentStreak);
        cards.put("longestStreakDays", longestStreak);

        return new UsageStatsVo(cards, dailyAgg.heatmap, trend, models, kinds);
    }

    /** 全量日清单：一次扫描派生 累计/峰值/热力图 三个指标 */
    private DailyAggregate aggregateDaily(String userId, LocalDate today) {
        List<Map<String, Object>> daily = usageLogMapper.statDailyTokens(userId, null);
        LocalDate heatStart = today.minusDays(HEATMAP_DAYS - 1L);
        List<Map<String, Object>> heatmap = new ArrayList<>();
        long totalTokens = 0;
        long peakDay = 0;
        for (Map<String, Object> row : daily) {
            long t = num(row.get("t"));
            long c = num(row.get("c"));
            totalTokens += t;
            peakDay = Math.max(peakDay, t);
            LocalDate d = LocalDate.parse(String.valueOf(row.get("d")));
            if (!d.isBefore(heatStart)) {
                Map<String, Object> cell = new LinkedHashMap<>();
                cell.put("date", String.valueOf(row.get("d")));
                cell.put("tokens", t);
                cell.put("count", c);
                heatmap.add(cell);
            }
        }
        return new DailyAggregate(totalTokens, peakDay, heatmap);
    }

    private Map<String, Map<LocalDate, Long>> groupByModel(List<Map<String, Object>> modelDaily) {
        Map<String, Map<LocalDate, Long>> byModel = new LinkedHashMap<>();
        for (Map<String, Object> row : modelDaily) {
            String model = row.get("model") == null ? UNKNOWN_LABEL : String.valueOf(row.get("model"));
            LocalDate d = LocalDate.parse(String.valueOf(row.get("d")));
            byModel.computeIfAbsent(model, k -> new LinkedHashMap<>())
                    .merge(d, num(row.get("t")), Long::sum);
        }
        return byModel;
    }

    /** 每日×模型 → 趋势序列（最多单独成线 MAX_MODELS 个，其余合并为「其他」排最后） */
    private Map<String, Object> buildTrend(List<LocalDate> days,
            Map<String, Map<LocalDate, Long>> byModel) {
        List<String> dayKeys = days.stream().map(LocalDate::toString).toList();
        // 模型按区间总量降序；单独成线的最多 MAX_MODELS 个，超出者（与既有「其他」行）合并为「其他」排最后
        Map<String, Map<LocalDate, Long>> named = new LinkedHashMap<>();
        Map<LocalDate, Long> other = new LinkedHashMap<>();
        for (Map.Entry<String, Map<LocalDate, Long>> e : byModel.entrySet()) {
            if (OTHER_LABEL.equals(e.getKey())) {
                e.getValue().forEach((d, v) -> other.merge(d, v, Long::sum));
            } else {
                named.put(e.getKey(), e.getValue());
            }
        }
        List<Map.Entry<String, Map<LocalDate, Long>>> ranked = named.entrySet().stream()
                .sorted(Comparator.comparingLong((Map.Entry<String, Map<LocalDate, Long>> e) ->
                        e.getValue().values().stream().mapToLong(Long::longValue).sum()).reversed())
                .toList();
        List<Map<String, Object>> series = new ArrayList<>();
        for (int i = 0; i < ranked.size(); i++) {
            Map.Entry<String, Map<LocalDate, Long>> e = ranked.get(i);
            if (i < MAX_MODELS) {
                Map<String, Object> line = new LinkedHashMap<>();
                line.put("model", e.getKey());
                line.put("label", labelOf(e.getKey()));
                line.put("values", days.stream().map(d -> e.getValue().getOrDefault(d, 0L)).toList());
                series.add(line);
            } else {
                e.getValue().forEach((d, v) -> other.merge(d, v, Long::sum));
            }
        }
        if (!other.isEmpty()) {
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("model", OTHER_LABEL);
            line.put("label", OTHER_LABEL);
            line.put("values", days.stream().map(d -> other.getOrDefault(d, 0L)).toList());
            series.add(line);
        }
        Map<String, Object> trend = new LinkedHashMap<>();
        trend.put("days", dayKeys);
        trend.put("series", series);
        return trend;
    }

    /** 模型用量占比：与趋势同窗口（近 N 日总量降序；含「其他」与「未记录」桶） */
    private List<Map<String, Object>> buildModelShares(Map<String, Map<LocalDate, Long>> byModel) {
        return byModel.entrySet().stream()
                .map(e -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("model", e.getKey());
                    m.put("label", labelOf(e.getKey()));
                    m.put("tokens", e.getValue().values().stream().mapToLong(Long::longValue).sum());
                    return m;
                })
                .sorted(Comparator.<Map<String, Object>>comparingLong(
                        m -> ((Number) m.get("tokens")).longValue()).reversed())
                .toList();
    }

    /** 按用途占比（近 N 日） */
    private List<Map<String, Object>> buildKinds(String userId, LocalDate today, int r) {
        List<Map<String, Object>> kinds = new ArrayList<>();
        for (Map<String, Object> row : usageLogMapper.statKindTokens(userId,
                today.minusDays(r - 1L).atStartOfDay())) {
            String k = String.valueOf(row.get("k"));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("kind", k);
            m.put("label", kindLabel(k));
            m.put("tokens", num(row.get("t")));
            m.put("count", num(row.get("c")));
            kinds.add(m);
        }
        return kinds;
    }

    /** 全量日清单聚合结果：累计 token、单日峰值、热力图单元格 */
    private static final class DailyAggregate {
        private final long totalTokens;
        private final long peakDay;
        private final List<Map<String, Object>> heatmap;

        private DailyAggregate(long totalTokens, long peakDay, List<Map<String, Object>> heatmap) {
            this.totalTokens = totalTokens;
            this.peakDay = peakDay;
            this.heatmap = heatmap;
        }
    }

    /** 最长连续天数：排序后相邻日期差 1 天即延续 */
    private int longestStreak(Set<LocalDate> days) {
        int best = 0, run = 0;
        LocalDate prev = null;
        for (LocalDate d : days) {
            run = (prev != null && prev.plusDays(1).equals(d)) ? run + 1 : 1;
            best = Math.max(best, run);
            prev = d;
        }
        return best;
    }

    /**
     * 当前连续天数：从今天起回数；今天尚无活跃则从昨天起回数（今天的连续性还没被打破，GitHub 口径）。
     */
    private int currentStreak(Set<LocalDate> days, LocalDate today) {
        if (!days.contains(today) && !days.contains(today.minusDays(1))){ return 0; }
        int run = 0;
        LocalDate cur = days.contains(today) ? today : today.minusDays(1);
        while (days.contains(cur)) {
            run++;
            cur = cur.minusDays(1);
        }
        return run;
    }

    private long num(Object o) {
        return o instanceof Number n ? n.longValue() : 0L;
    }

    /**
     * 模型引用的展示名：`providerId/modelId` 取「/」后的模型名（不展示供应商 UUID）；
     * 遗留纯模型名原样。聚合 key 仍为完整引用——不同供应商的同名模型是不同配置，tokens 分开统计。
     */
    private String labelOf(String modelRef) {
        if (modelRef == null || modelRef.isBlank()){ return UNKNOWN_LABEL; }
        return modelRef.contains("/") ? modelRef.substring(modelRef.lastIndexOf('/') + 1) : modelRef;
    }
}
