package com.wenqu.ai.service.market;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.wenqu.ai.mapper.MarketInstallLogMapper;
import com.wenqu.ai.mapper.MarketItemMapper;
import com.wenqu.ai.model.MarketInstallLog;
import com.wenqu.ai.model.MarketItem;
import com.wenqu.ai.vo.market.MarketItemStatsVo;
import com.wenqu.ai.vo.market.MarketRecentInstallerVo;
import com.wenqu.ai.vo.market.MarketStatPointVo;
import com.wenqu.ai.vo.market.MarketStatsVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 市场作者统计：近 N 天安装趋势、最近安装人与安装流水保留期清理。
 * 从 {@link MarketService} 拆出。
 */
@Slf4j
@RequiredArgsConstructor
class MarketStatsService {

    /** 安装流水保留天数（作者趋势/最近安装人；固定口径，不做配置项） */
    static final int INSTALL_LOG_RETENTION_DAYS = 180;

    private final MarketItemMapper itemMapper;
    private final MarketInstallLogMapper installLogMapper;
    private final MarketViewAssembler viewAssembler;

    /** 作者数据：近 N 天安装趋势 + 最近安装人（流水聚合，仅作者/管理员可看）。 */
    MarketStatsVo myStats(String uid, int days) {
        int d = days <= 0 ? 30 : Math.min(Math.max(days, 7), 90);
        LocalDate start = LocalDate.now().minusDays(d - 1L);
        List<MarketItem> mine = itemMapper.selectList(new QueryWrapper<MarketItem>()
                .eq("author_uid", uid));
        Map<String, Integer> count30 = new LinkedHashMap<>();
        Map<String, List<MarketStatPointVo>> series = new LinkedHashMap<>();
        Map<String, List<MarketRecentInstallerVo>> recents = new LinkedHashMap<>();
        for (MarketItem it : mine) {
            count30.put(it.getId(), 0);
            series.put(it.getId(), emptySeries(start, d));
            recents.put(it.getId(), new ArrayList<>());
        }
        Map<String, String> names = mine.isEmpty() ? Map.of()
                : accumulateInstallLogs(mine, start, count30, series, recents);
        Map<String, MarketItemStatsVo> byItem = new LinkedHashMap<>();
        for (MarketItem it : mine) {
            List<MarketRecentInstallerVo> recent = new ArrayList<>();
            for (MarketRecentInstallerVo r : recents.get(it.getId())) {
                recent.add(new MarketRecentInstallerVo(r.uid(), r.time(),
                        names.getOrDefault(r.uid(), r.uid())));
            }
            byItem.put(it.getId(), new MarketItemStatsVo(
                    count30.get(it.getId()), series.get(it.getId()), recent));
        }
        return new MarketStatsVo(d, byItem);
    }

    /** 统计窗口内逐日的零值点。 */
    private static List<MarketStatPointVo> emptySeries(LocalDate start, int days) {
        List<MarketStatPointVo> out = new ArrayList<>(days);
        for (int i = 0; i < days; i++) {
            out.add(new MarketStatPointVo(start.plusDays(i).toString(), 0));
        }
        return out;
    }

    /**
     * 把安装流水折进趋势与最近安装人（去重、每人最多 5 条）。
     *
     * @return 最近安装人的显示名（uid → 名字）
     */
    private Map<String, String> accumulateInstallLogs(List<MarketItem> mine, LocalDate start,
                                                      Map<String, Integer> count30,
                                                      Map<String, List<MarketStatPointVo>> series,
                                                      Map<String, List<MarketRecentInstallerVo>> recents) {
        List<MarketInstallLog> logs = installLogMapper.selectList(
                new QueryWrapper<MarketInstallLog>()
                        .in("item_id", mine.stream().map(MarketItem::getId).toList())
                        .ge("create_time", start.atStartOfDay())
                        .orderByDesc("create_time"));
        Map<String, Map<String, Integer>> dayCounts = new LinkedHashMap<>();
        Set<String> recentUids = new LinkedHashSet<>();
        AccumState state = new AccumState(count30, series, recents, dayCounts, recentUids);
        for (MarketInstallLog row : logs) {
            accumulateOne(row, state);
        }
        for (Map.Entry<String, List<MarketStatPointVo>> e : series.entrySet()) {
            Map<String, Integer> counts = dayCounts.getOrDefault(e.getKey(), Map.of());
            List<MarketStatPointVo> filled = new ArrayList<>(e.getValue().size());
            for (MarketStatPointVo p : e.getValue()) {
                filled.add(new MarketStatPointVo(p.date(), counts.getOrDefault(p.date(), 0)));
            }
            e.setValue(filled);
        }
        return viewAssembler.authorNames(recentUids);
    }

    /** 流水聚合的共享缓冲区（计数、逐日分布、最近安装人与去重集合）。 */
    private record AccumState(Map<String, Integer> count30,
                              Map<String, List<MarketStatPointVo>> series,
                              Map<String, List<MarketRecentInstallerVo>> recents,
                              Map<String, Map<String, Integer>> dayCounts,
                              Set<String> recentUids) {
    }

    private static void accumulateOne(MarketInstallLog row, AccumState state) {
        List<MarketStatPointVo> points = state.series().get(row.getItemId());
        if (points == null || row.getCreateTime() == null){ return; }
        state.count30().merge(row.getItemId(), 1, Integer::sum);
        state.dayCounts().computeIfAbsent(row.getItemId(), k -> new LinkedHashMap<>())
                .merge(row.getCreateTime().toLocalDate().toString(), 1, Integer::sum);
        List<MarketRecentInstallerVo> recent = state.recents().get(row.getItemId());
        boolean seen = recent.stream().anyMatch(r -> row.getUid().equals(r.uid()));
        if (!seen && recent.size() < 5) {
            recent.add(new MarketRecentInstallerVo(row.getUid(), row.getCreateTime().toString(), null));
            state.recentUids().add(row.getUid());
        }
    }

    /** 安装流水清理：保留期外的行直接删（固定 180 天，由调度中心按清理节拍调用）。 */
    void cleanupInstallLogs() {
        LocalDateTime before = LocalDateTime.now().minusDays(INSTALL_LOG_RETENTION_DAYS);
        int deleted = installLogMapper.delete(new QueryWrapper<MarketInstallLog>()
                .lt("create_time", before));
        if (deleted > 0) {
            log.info("[MARKET] 安装流水清理完成：删除 {} 条（保留 {} 天）", deleted, INSTALL_LOG_RETENTION_DAYS);
        }
    }
}
