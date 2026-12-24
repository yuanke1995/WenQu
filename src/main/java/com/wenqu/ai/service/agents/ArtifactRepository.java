package com.wenqu.ai.service.agents;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.mapper.ArtifactMapper;
import com.wenqu.ai.mapper.SessionMapper;
import com.wenqu.ai.model.Artifact;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.util.PreviewTypes;
import com.wenqu.ai.service.workspace.WorkspaceService;
import lombok.RequiredArgsConstructor;

/**
 * 产物数据访问协作者：列表查询/筛选/排序、会话标题批量读取、归属迁移与删除等落库操作。
 *
 * <p>从 {@link ArtifactService} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Component
@RequiredArgsConstructor
public class ArtifactRepository {

    private static final Logger LOG = LoggerFactory.getLogger(ArtifactService.class);

    private final ArtifactMapper artifactMapper;
    private final SessionMapper sessionMapper;
    private final WorkspaceService projectService;

    Artifact selectById(String id) {
        return id == null ? null : artifactMapper.selectById(id);
    }

    List<Artifact> findActiveBySession(String sessionId) {
        return artifactMapper.selectList(new LambdaQueryWrapper<Artifact>()
                .eq(Artifact::getSessionId, sessionId)
                .eq(Artifact::getDeleted, 0)
                .orderByAsc(Artifact::getCreateTime));
    }

    void moveSession(String artifactId, String toSessionId) {
        artifactMapper.update(null, new LambdaUpdateWrapper<Artifact>()
                .eq(Artifact::getId, artifactId)
                .set(Artifact::getSessionId, toSessionId));
    }

    void updateWorkspaceId(String artifactId, String target) {
        // 置空必须走 wrapper 显式 set：updateById 的 NOT_NULL 策略会跳过 null 列
        artifactMapper.update(null, new LambdaUpdateWrapper<Artifact>()
                .eq(Artifact::getId, artifactId)
                .set(Artifact::getWorkspaceId, target));
    }

    void updateDisplayName(String artifactId, String name) {
        artifactMapper.update(null, new LambdaUpdateWrapper<Artifact>()
                .eq(Artifact::getId, artifactId)
                .set(Artifact::getDisplayName, name));
    }

    String resolveMoveTarget(String uid, String workspaceId) {
        return projectService.resolveMoveTarget(uid, workspaceId);
    }

    void deleteById(String id) {
        artifactMapper.deleteById(id);
    }

    boolean hasArtifacts(String sessionId) {
        return artifactMapper.selectCount(new LambdaQueryWrapper<Artifact>()
                .eq(Artifact::getSessionId, sessionId)
                .eq(Artifact::getDeleted, 0)) > 0;
    }

    Artifact findByObjectKey(String objectKey) {
        List<Artifact> rows = artifactMapper.selectList(new LambdaQueryWrapper<Artifact>()
                .eq(Artifact::getObjectKey, objectKey)
                .last("LIMIT 1"));
        return rows.isEmpty() ? null : rows.get(0);
    }

    Artifact findById(String id) {
        return artifactMapper.selectById(id);
    }

    List<Artifact> listAllActiveByUid(String uid) {
        return artifactMapper.selectList(new LambdaQueryWrapper<Artifact>()
                .eq(Artifact::getUid, uid)
                .eq(Artifact::getDeleted, 0));
    }

    List<Artifact> listExpired(int retentionDays) {
        LocalDateTime before = LocalDateTime.now().minusDays(retentionDays);
        return artifactMapper.selectList(new LambdaQueryWrapper<Artifact>()
                .eq(Artifact::getDeleted, 0)
                .lt(Artifact::getCreateTime, before));
    }

    /** 按会话读取产物（带异常兜底）。 */
    List<Artifact> listBySession(String uid, String sessionId, LocalDateTime since) {
        try {
            LambdaQueryWrapper<Artifact> w = new LambdaQueryWrapper<Artifact>()
                    .eq(Artifact::getUid, uid)
                    .eq(Artifact::getSessionId, sessionId)
                    .eq(Artifact::getDeleted, 0)
                    .orderByAsc(Artifact::getCreateTime);
            if (since != null){ w.ge(Artifact::getCreateTime, since); }
            return artifactMapper.selectList(w);
        } catch (Exception e) {
            LOG.warn("[ARTIFACT] 按会话读取产物失败 session={}: {}", sessionId, e.getMessage());
            return List.of();
        }
    }

    /** 列表筛选入参包（关键词/工作区/类型/时间/即将清理/排序白名单）。 */
    record FilterQuery(String uid, String keyword, String workspaceId, String kind, String timeRange,
                       Boolean expiring, int retentionDays, String sortKey) {
        FilterQuery withExpiring(Boolean v) {
            return new FilterQuery(uid, keyword, workspaceId, kind, timeRange, v, retentionDays, sortKey);
        }

        FilterQuery withRetentionDays(int v) {
            return new FilterQuery(uid, keyword, workspaceId, kind, timeRange, expiring, v, sortKey);
        }

        FilterQuery withSortKey(String v) {
            return new FilterQuery(uid, keyword, workspaceId, kind, timeRange, expiring, retentionDays, v);
        }
    }

    static FilterQuery filterQuery(String uid, String keyword, String workspaceId, String kind, String timeRange) {
        return new FilterQuery(uid, keyword, workspaceId, kind, timeRange, null, 0, null);
    }

    /** 列表完整筛选查询（关键词/工作区/类型/时间/即将清理/排序白名单）。 */
    List<Artifact> listFiltered(FilterQuery f) {
        String uid = f.uid();
        String keyword = f.keyword();
        String workspaceId = f.workspaceId();
        String kind = f.kind();
        String timeRange = f.timeRange();
        Boolean expiring = f.expiring();
        int retentionDays = f.retentionDays();
        String sortKey = f.sortKey();
        LocalDateTime now = LocalDateTime.now();
        LambdaQueryWrapper<Artifact> w = new LambdaQueryWrapper<Artifact>()
                .eq(Artifact::getUid, uid)
                .eq(Artifact::getDeleted, 0);
        applyKeywordFilter(w, keyword);
        applyWorkspaceFilter(w, workspaceId);
        if (!applyKindFilter(w, kind)){ return List.of(); }
        applyTimeFilter(w, timeRange, now, expiring, retentionDays);
        applySort(w, sortKey);
        return artifactMapper.selectList(w);
    }

    /** 关键词过滤：文件名 / 显示名 / 说明三者按「或」组合，外层仍与本查询其它条件是「与」。 */
    private static void applyKeywordFilter(LambdaQueryWrapper<Artifact> w, String keyword) {
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            // 说明里常有关键词，只搜文件名会漏；三者按「或」组合，外层仍与本查询其它条件是「与」
            w.and(q -> q.like(Artifact::getFilename, kw)
                    .or().like(Artifact::getDisplayName, kw)
                    .or().like(Artifact::getDescription, kw));
        }
    }

    /** 工作区过滤：__unassigned__ 只看未挂工作区，普通值精确匹配。 */
    private static void applyWorkspaceFilter(LambdaQueryWrapper<Artifact> w, String workspaceId) {
        if (ArtifactService.UNASSIGNED_WORKSPACE.equals(workspaceId)) {
            w.isNull(Artifact::getWorkspaceId);
        } else if (workspaceId != null && !workspaceId.isBlank()) {
            w.eq(Artifact::getWorkspaceId, workspaceId);
        }
    }

    /** 类型分组过滤；未知分组且无对应扩展名时返回 false（调用方直接返回空列表）。 */
    private static boolean applyKindFilter(LambdaQueryWrapper<Artifact> w, String kind) {
        if (kind == null || kind.isBlank() || "all".equalsIgnoreCase(kind)){ return true; }
        String k = kind.trim().toLowerCase(Locale.ROOT);
        if ("other".equals(k)) {
            // ext 为 NULL 或不在任何已知分组里；NOT IN 对 NULL 不成立，所以先显式兜住 NULL
            w.and(q -> q.isNull(Artifact::getExt)
                    .or().notIn(Artifact::getExt, PreviewTypes.ARTIFACT_KIND_EXTS));
            return true;
        }
        Set<String> exts = PreviewTypes.extsOfKind(k);
        if (exts.isEmpty()){ return false; }
        w.in(Artifact::getExt, exts);
        return true;
    }

    /** 时间范围与「即将清理」过滤。 */
    private static void applyTimeFilter(LambdaQueryWrapper<Artifact> w, String timeRange, LocalDateTime now,
                                        Boolean expiring, int retentionDays) {
        LocalDateTime start = timeRangeStart(timeRange, now);
        if (start != null){ w.ge(Artifact::getCreateTime, start); }
        if (Boolean.TRUE.equals(expiring)) {
            // 到期时间 = create_time + retentionDays；未来 7 天内到期 ⇒ create_time ≤ now+7-retention。
            // 已过期的（清理任务还没跑到）不算「即将清理」，否则概览数字会一直虚高
            LocalDateTime earliest = now.minusDays(retentionDays);
            LocalDateTime deadline = now.plusDays(7).minusDays(retentionDays);
            w.ge(Artifact::getCreateTime, earliest).le(Artifact::getCreateTime, deadline);
        }
    }

    /** 排序白名单落地（name_asc 交给内存排序，不在库里 ORDER BY）。 */
    private static void applySort(LambdaQueryWrapper<Artifact> w, String sortKey) {
        switch (sortKey) {
            case "time_asc" -> w.orderByAsc(Artifact::getCreateTime);
            case "size_desc" -> w.orderByDesc(Artifact::getSize).orderByDesc(Artifact::getCreateTime);
            case "size_asc" -> w.orderByAsc(Artifact::getSize).orderByDesc(Artifact::getCreateTime);
            case "name_asc" -> { /* 名称要按显示名（display_name 可能为 NULL），查出后内存排序 */ }
            default -> w.orderByDesc(Artifact::getCreateTime);
        }
    }

    /** 时间范围起点；null = 不限 */
    private static LocalDateTime timeRangeStart(String timeRange, LocalDateTime now) {
        if (timeRange == null || timeRange.isBlank() || "all".equalsIgnoreCase(timeRange)){ return null; }
        return switch (timeRange.trim().toLowerCase(Locale.ROOT)) {
            case "7d" -> now.minusDays(7);
            case "30d" -> now.minusDays(30);
            case "90d" -> now.minusDays(90);
            case "mtd" -> LocalDate.now().withDayOfMonth(1).atStartOfDay();
            default -> null;
        };
    }

    /** 批量取会话标题：去重后一次 selectBatchIds，避免逐行查会话造成 N+1 */
    Map<String, String> sessionTitles(List<Artifact> rows) {
        Set<String> ids = new java.util.HashSet<>();
        for (Artifact row : rows) {
            if (row.getSessionId() != null && !row.getSessionId().isBlank()){ ids.add(row.getSessionId()); }
        }
        if (ids.isEmpty()){ return Map.of(); }
        Map<String, String> out = new LinkedHashMap<>();
        try {
            for (Session s : sessionMapper.selectBatchIds(ids)) {
                if (s != null && s.getId() != null) {
                    out.put(s.getId(), s.getTitle() == null ? "" : s.getTitle());
                }
            }
        } catch (Exception e) {
            // 标题只是辅助信息；查不到就退化成「来源会话已删除」，不影响列表本身
            LOG.warn("[ARTIFACT] 会话标题批量读取失败: {}", e.getMessage());
        }
        return out;
    }

    /** 排序白名单：只认五个枚举，其余一律回落到最新优先 */
    static String sortKey(String sort) {
        if (sort == null){ return "time_desc"; }
        return switch (sort.trim().toLowerCase(Locale.ROOT)) {
            case "time_asc", "size_desc", "size_asc", "name_asc" -> sort.trim().toLowerCase(Locale.ROOT);
            default -> "time_desc";
        };
    }
}
