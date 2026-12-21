package com.wenqu.ai.service;

import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.mapper.MarketInstallLogMapper;
import com.wenqu.ai.mapper.MarketInstallMapper;
import com.wenqu.ai.mapper.MarketItemMapper;
import com.wenqu.ai.mapper.MarketVersionMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.mapper.UserMcpMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.model.MarketInstall;
import com.wenqu.ai.model.MarketInstallLog;
import com.wenqu.ai.model.MarketItem;
import com.wenqu.ai.vo.market.MarketCountsVo;
import com.wenqu.ai.vo.market.MarketDetailVo;
import com.wenqu.ai.vo.market.MarketInstallVo;
import com.wenqu.ai.vo.market.MarketInstalledPageVo;
import com.wenqu.ai.vo.market.MarketItemStatsVo;
import com.wenqu.ai.vo.market.MarketItemVo;
import com.wenqu.ai.vo.market.MarketMcpQuotaVo;
import com.wenqu.ai.vo.market.MarketRecentInstallerVo;
import com.wenqu.ai.vo.market.MarketStatPointVo;
import com.wenqu.ai.vo.market.MarketStatsVo;
import com.wenqu.ai.vo.market.MarketUpdatesVo;
import com.wenqu.ai.vo.market.MarketVersionsVo;
import com.wenqu.ai.vo.market.MarketVersionVo;
import com.wenqu.ai.model.MarketVersion;
import com.wenqu.ai.model.User;
import com.wenqu.ai.model.UserMcp;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.skill.UserSkillStore;
import com.wenqu.ai.skill.WenquSkillRepository;
import com.wenqu.ai.util.McpServerRules;
import com.wenqu.ai.util.RequestUser;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * 市场：上架 → 发现 → 一键安装。物品类型（{@code item_type}）：
 * <ul>
 *   <li><b>skill</b> 技能：payload = zip 快照，安装 = 复制进本人技能目录（与上传 zip 同校验链）；</li>
 *   <li><b>agent</b> 应用模板：payload = {agent 配置快照, 可选绑定工作流 DSL}，安装 = <b>fork</b>
 *       成安装人自己的智能体（引用按安装人权限裁剪并逐项告警）；</li>
 *   <li><b>workflow</b> 工作流：payload = {name, description, dsl}，安装 = 创建为自己的草稿；</li>
 *   <li>官方条目（{@code author_uid=system}，内置模板启动期种入）：显示「平台官方」，不可删只可下架。</li>
 * </ul>
 *
 * <h3>核心语义：安装即复制（fork）</h3>
 * 物品包是上架那一刻的<b>快照</b>（skill=zip、agent/workflow=JSON，落 {@code user-data/market/{type}/{id}}），
 * 安装把快照完整复制进用户自己的资产，装完与市场条目再无引用关系——
 * 与全平台「业务资产归使用者」的所有权约定一致。因此：
 * <ul>
 *   <li>没有订阅/运行时依赖：作者改版、下架、删除都不影响已装副本；</li>
 *   <li>「有更新」由<b>内容指纹</b>（快照文件的 SHA-256）驱动，不依赖版本号——
 *       作者忘升版本号也能检出内容变化，反之只改市场卡片文案（简介/标签）不会误报；</li>
 *   <li>上架校验链与普通用户上传完全相同（市场快照内容来自其他用户，信任边界不放宽）。</li>
 * </ul>
 *
 * @author yuanke
 */
@Slf4j
@Service
public class MarketService {
    /** 统一审计事件：同一份格式串派生日志与结构化事件，不再两处抄 */
    private final AuditService audit;

    private static final int MAX_SUMMARY = 256;
    private static final int MAX_NAME = 128;
    private static final int DEFAULT_PAGE_SIZE = 24;
    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_PAGE = 10000;
    private static final int MAX_SKILL_MD_BYTES = 512 * 1024;
    private static final int MAX_PAYLOAD_JSON_BYTES = 512 * 1024;
    private static final int MAX_RELEASE_NOTE = 4000;
    private static final int MAX_SKILL_FILES = 50;
    private static final int VERSION_KEEP = 20;
    /** 安装流水保留天数（作者趋势/最近安装人；固定口径，不做配置项） */
    public static final int INSTALL_LOG_RETENTION_DAYS = 180;
    /** 版本发布序号：毫秒时间戳 + 进程内自增，保证同一秒多次发布也能稳定排序 */
    private static final AtomicLong VERSION_SEQ = new AtomicLong();

    private final MarketItemMapper itemMapper;
    private final MarketInstallMapper installMapper;
    private final MarketVersionMapper versionMapper;
    private final MarketInstallLogMapper installLogMapper;
    private final UserSkillStore skillStore;
    private final WenquSkillRepository skillRepository;
    private final UserMapper userMapper;
    private final RoleService roleService;
    private final AgentService agentService;
    private final WorkflowService workflowService;
    private final KnowledgeBaseMapper kbMapper;
    private final UserMcpMapper userMcpMapper;
    private final McpClientService mcpClientService;
    private final ResourceVisibilityService visibility;
    private final UserRoleService userRoleService;
    /** 物品包落盘与读取（路径校验/大小上限/坏包 fail-loud 的唯一出口） */
    private final MarketPayloadStore payloadStore;

    /** 只包住多表写：payload 打包与快照文件写在事务外，避免把 zip I/O 一起挂进事务。 */
    private final TransactionTemplate tx;

    public MarketService(
            MarketItemMapper itemMapper, MarketInstallMapper installMapper,
            MarketVersionMapper versionMapper, MarketInstallLogMapper installLogMapper,
            UserSkillStore skillStore, WenquSkillRepository skillRepository,
            UserMapper userMapper, RoleService roleService,
            AgentService agentService, WorkflowService workflowService,
            KnowledgeBaseMapper kbMapper, UserMcpMapper userMcpMapper,
            McpClientService mcpClientService,
            ResourceVisibilityService visibility, UserRoleService userRoleService,
            MarketPayloadStore payloadStore,
            AuditService audit, PlatformTransactionManager txManager) {
        this.audit = audit;
        this.tx = new TransactionTemplate(txManager);
        this.itemMapper = itemMapper;
        this.installMapper = installMapper;
        this.versionMapper = versionMapper;
        this.installLogMapper = installLogMapper;
        this.skillStore = skillStore;
        this.skillRepository = skillRepository;
        this.userMapper = userMapper;
        this.roleService = roleService;
        this.agentService = agentService;
        this.workflowService = workflowService;
        this.kbMapper = kbMapper;
        this.userMcpMapper = userMcpMapper;
        this.mcpClientService = mcpClientService;
        this.visibility = visibility;
        this.payloadStore = payloadStore;
        this.userRoleService = userRoleService;
    }

    // ==================== 读：列表 / 详情 ====================

    /**
     * 市场列表：上架中的物品 + 我自己上架的（含已下架，便于重新上架）。
     * 每条带 installed / hasUpdate / mine 徽标与作者显示名。
     *
     * <p>排序只接受白名单（update_time / install_count），分页在 SQL 层完成；
     * 越界参数按默认值收口，避免把前端传来的任意值拼进 LIMIT。</p>
     */
    /** 市场列表查询包：用户/类型/关键词/标签/仅自己/排序/分页。 */
    public record ListReq(String uid, String type, String keyword, String tag, boolean mineOnly,
                          String sort, int page, int pageSize) {
    }

    public List<MarketItemVo> list(ListReq req) {
        String uid = req.uid();
        String type = req.type();
        String keyword = req.keyword();
        String tag = req.tag();
        QueryWrapper<MarketItem> w = listWrapper(uid, type, keyword, tag, req.mineOnly());
        String sortCol = MarketCodecs.sortColumn(req.sort());
        w.orderByDesc(sortCol);
        if (!"update_time".equals(sortCol)){ w.orderByDesc("update_time"); }
        int size = req.pageSize() <= 0 ? DEFAULT_PAGE_SIZE : Math.min(req.pageSize(), MAX_PAGE_SIZE);
        int current = Math.max(1, Math.min(req.page(), MAX_PAGE));
        w.last("LIMIT " + size + " OFFSET " + (long) (current - 1) * size);
        List<MarketItem> items = itemMapper.selectList(w);

        Map<String, MarketInstall> installed = installsOf(uid,
                items.stream().map(MarketItem::getId).collect(Collectors.toSet()));
        Map<String, String> authorNames = authorNames(items.stream()
                .map(MarketItem::getAuthorUid).collect(Collectors.toSet()));
        List<MarketItemVo> views = items.stream()
                .map(i -> view(i, installed.get(i.getId()), authorNames, uid))
                .collect(Collectors.toList());
        return enrichMcpViews(uid, views, items);
    }

    /** 列表总数（与列表同筛选条件；排序与分页不参与）。 */
    public long total(String uid, String type, String keyword, String tag, boolean mineOnly) {
        return itemMapper.selectCount(listWrapper(uid, type, keyword, tag, mineOnly));
    }

    /** 排序白名单：未知值一律按「最新」处理，不把前端字符串直接拼进 SQL。 */

    /**
     * 我安装的：安装记录 join 现存条目，按最近一次安装时间倒序。
     * <p>个人安装量小，筛选与分页在内存完成；条目被删除时安装记录已随删除清理，不会出现幽灵行。</p>
     */
    public MarketInstalledPageVo installed(String uid, String type, String keyword, int page, int pageSize) {
        String t = type == null ? "" : type.trim();
        String k = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        List<InstalledEntry> matched = installedEntries(uid).stream()
                .filter(e -> t.isEmpty() || t.equals(e.item.getItemType()))
                .filter(e -> k.isEmpty() || MarketCodecs.matchesKeyword(e.item, k))
                .collect(Collectors.toList());
        int size = pageSize <= 0 ? DEFAULT_PAGE_SIZE : Math.min(pageSize, MAX_PAGE_SIZE);
        int current = Math.max(1, Math.min(page, MAX_PAGE));
        int from = Math.min((current - 1) * size, matched.size());
        int to = Math.min(from + size, matched.size());
        List<InstalledEntry> slice = matched.subList(from, to);
        List<MarketItem> rows = slice.stream().map(e -> e.item).collect(Collectors.toList());
        Map<String, MarketInstall> recs = new LinkedHashMap<>();
        for (InstalledEntry e : slice){ recs.put(e.item.getId(), e.rec); }
        Map<String, String> names = authorNames(rows.stream()
                .map(MarketItem::getAuthorUid).collect(Collectors.toSet()));
        List<MarketItemVo> views = rows.stream()
                .map(i -> view(i, recs.get(i.getId()), names, uid))
                .collect(Collectors.toList());
        return new MarketInstalledPageVo(enrichMcpViews(uid, views, rows), matched.size(), current, size, null);
    }

    /**
     * 可更新清单：已装、条目仍上架中且内容指纹变化。
     * MCP 没有覆盖更新动作（目录只负责首次接入），不参与更新与批量更新。
     */
    public MarketUpdatesVo updates(String uid) {
        List<InstalledEntry> entries = installedEntries(uid).stream()
                .filter(e -> MarketCodecs.isUpdatable(e.item, e.rec))
                .collect(Collectors.toList());
        List<MarketItem> rows = entries.stream().map(e -> e.item).collect(Collectors.toList());
        Map<String, MarketInstall> recs = new LinkedHashMap<>();
        for (InstalledEntry e : entries){ recs.put(e.item.getId(), e.rec); }
        Map<String, String> names = authorNames(rows.stream()
                .map(MarketItem::getAuthorUid).collect(Collectors.toSet()));
        List<MarketItemVo> views = rows.stream()
                .map(i -> view(i, recs.get(i.getId()), names, uid))
                .collect(Collectors.toList());
        return new MarketUpdatesVo(views, views.size());
    }

    /**
     * 版本历史 + 已装版本之后的新说明（更新弹窗用）。
     * <p>匹配用内容指纹而不是版本号：作者忘升版本号时仍能正确切出「装后新增的说明」。</p>
     */
    public MarketVersionsVo versions(String uid, String id) {
        requireViewable(uid, id);
        List<MarketVersion> rows = versionMapper.selectList(new QueryWrapper<MarketVersion>()
                .eq("item_id", id).orderByDesc("released_at_ms").orderByDesc("create_time"));
        MarketInstall rec = installsOf(uid, Set.of(id)).get(id);
        String installedHash = rec == null ? null : MarketCodecs.normalizeHash(rec.getContentHash());
        int installedIndex = -1;
        if (installedHash != null) {
            for (int i = 0; i < rows.size(); i++) {
                if (installedHash.equals(MarketCodecs.normalizeHash(rows.get(i).getContentHash()))) {
                    installedIndex = i;
                    break;
                }
            }
        }
        boolean matched = installedIndex >= 0;
        List<MarketVersion> fresh = matched ? rows.subList(0, installedIndex) : rows;
        return new MarketVersionsVo(versionVos(rows), versionVos(fresh), matched);
    }

    private static List<MarketVersionVo> versionVos(List<MarketVersion> rows) {
        return rows.stream()
                .map(v -> new MarketVersionVo(v.getVersion(), v.getReleaseNote(),
                        v.getCreateTime() == null ? null : v.getCreateTime().toString()))
                .toList();
    }

    /** 编辑展示信息：只动卡片文案，不动快照、版本与指纹，因此不会产生新版本、不会触发「有更新」。 */
    public MarketItemVo updateMeta(String uid, String id, String summary, String description, String tags) {
        MarketItem item = requireManageable(uid, id);
        String s = MarketCodecs.clean(summary, MAX_SUMMARY, "简介");
        itemMapper.update(null, new UpdateWrapper<MarketItem>()
                .eq("id", item.getId())
                .set("summary", s)
                .set("description", description == null ? "" : description.trim())
                .set("tags", MarketCodecs.normalizeTags(tags)));
        audit.record("[AUDIT] 市场编辑信息 uid={} item={}", uid, id);
        MarketItem fresh = itemMapper.selectById(id);
        return view(fresh, installsOf(uid, Set.of(id)).get(id),
                authorNames(Set.of(fresh.getAuthorUid())), uid);
    }

    /** 作者数据：近 N 天安装趋势 + 最近安装人（流水聚合，仅作者/管理员可看）。 */
    public MarketStatsVo myStats(String uid, int days) {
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
        for (MarketInstallLog row : logs) {
            List<MarketStatPointVo> points = series.get(row.getItemId());
            if (points == null || row.getCreateTime() == null){ continue; }
            count30.merge(row.getItemId(), 1, Integer::sum);
            dayCounts.computeIfAbsent(row.getItemId(), k -> new LinkedHashMap<>())
                    .merge(row.getCreateTime().toLocalDate().toString(), 1, Integer::sum);
            List<MarketRecentInstallerVo> recent = recents.get(row.getItemId());
            boolean seen = recent.stream().anyMatch(r -> row.getUid().equals(r.uid()));
            if (!seen && recent.size() < 5) {
                recent.add(new MarketRecentInstallerVo(row.getUid(), row.getCreateTime().toString(), null));
                recentUids.add(row.getUid());
            }
        }
        for (Map.Entry<String, List<MarketStatPointVo>> e : series.entrySet()) {
            Map<String, Integer> counts = dayCounts.getOrDefault(e.getKey(), Map.of());
            List<MarketStatPointVo> filled = new ArrayList<>(e.getValue().size());
            for (MarketStatPointVo p : e.getValue()) {
                filled.add(new MarketStatPointVo(p.date(), counts.getOrDefault(p.date(), 0)));
            }
            e.setValue(filled);
        }
        return authorNames(recentUids);
    }

    /** 安装流水清理：保留期外的行直接删（固定 180 天，由调度中心按清理节拍调用）。 */
    public void cleanupInstallLogs() {
        LocalDateTime before = LocalDateTime.now().minusDays(INSTALL_LOG_RETENTION_DAYS);
        int deleted = installLogMapper.delete(new QueryWrapper<MarketInstallLog>()
                .lt("create_time", before));
        if (deleted > 0) {
            log.info("[MARKET] 安装流水清理完成：删除 {} 条（保留 {} 天）", deleted, INSTALL_LOG_RETENTION_DAYS);
        }
    }

    private List<InstalledEntry> installedEntries(String uid) {
        List<MarketInstall> recs = installMapper.selectList(new QueryWrapper<MarketInstall>()
                .eq("uid", uid).orderByDesc("update_time").orderByDesc("id"));
        if (recs.isEmpty()){ return List.of(); }
        Set<String> ids = recs.stream().map(MarketInstall::getItemId).collect(Collectors.toSet());
        Map<String, MarketItem> byId = new LinkedHashMap<>();
        for (MarketItem it : itemMapper.selectBatchIds(ids)){ byId.put(it.getId(), it); }
        List<InstalledEntry> out = new ArrayList<>();
        Map<String, String> mcpUrlByName = null;
        for (MarketInstall rec : recs) {
            MarketItem item = byId.get(rec.getItemId());
            if (item == null){ continue; }
            // MCP 的真相是用户侧真实配置（c_ai_user_mcp）：配置被删后只剩安装记录，不能继续算「已安装」
            if (MarketItem.TYPE_MCP.equals(item.getItemType())) {
                if (mcpUrlByName == null) {
                    mcpUrlByName = new LinkedHashMap<>();
                    for (UserMcp row : userMcpMapper.selectList(
                            new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<UserMcp>()
                                    .eq(UserMcp::getUid, uid))) {
                        mcpUrlByName.put(row.getName(), row.getUrl());
                    }
                }
                String name;
                String url;
                try {
                    JSONObject payload = payloadJson(item);
                    name = MarketCodecs.str(payload, "name");
                    url = MarketCodecs.str(payload, "url");
                } catch (RuntimeException e) {
                    continue;
                }
                if (name == null || url == null || !url.equals(mcpUrlByName.get(name))){ continue; }
            }
            out.add(new InstalledEntry(item, rec));
        }
        return out;
    }

    /** 安装记录 + 现存条目（安装清单与可更新清单的共用数据源）。 */
    private static final class InstalledEntry {
        private final MarketItem item;
        private final MarketInstall rec;

        private InstalledEntry(MarketItem item, MarketInstall rec) {
            this.item = item;
            this.rec = rec;
        }
    }

    /**
     * 页签计数：三个类型页签各数自己那一类，「我的上架」跨类型。
     * 计数不能跟着当前页签的类型过滤，否则切页签时三个角标会全变成同一类物品的数量。
     * 与列表共用关键词/标签条件；不套列表的条数上限，因此列表被截断时计数仍是全量。
     */
    public MarketCountsVo counts(String uid, String keyword, String tag) {
        Map<String, Long> byType = new LinkedHashMap<>();
        for (String type : List.of(MarketItem.TYPE_SKILL, MarketItem.TYPE_AGENT,
                MarketItem.TYPE_WORKFLOW, MarketItem.TYPE_MCP)) {
            byType.put(type, count(uid, type, keyword, tag, false));
        }
        // 「我安装的」角标与汇总条：已装总数 + 可更新数（MCP 与已下架不参与更新）
        List<InstalledEntry> installed = installedEntries(uid);
        long updates = installed.stream().filter(e -> MarketCodecs.isUpdatable(e.item, e.rec)).count();
        // MCP 配额（「已达上限（N/10）」文案与四态判定的同源数据）：一张卡都不用猜
        Long used = userMcpMapper.selectCount(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<UserMcp>()
                        .eq(UserMcp::getUid, uid));
        return new MarketCountsVo(byType, count(uid, null, keyword, tag, true), installed.size(), updates,
                new MarketMcpQuotaVo(used == null ? 0 : used.intValue(), McpServerRules.MAX_SERVERS_PER_USER));
    }

    private long count(String uid, String type, String keyword, String tag, boolean mineOnly) {
        return itemMapper.selectCount(listWrapper(uid, type, keyword, tag, mineOnly));
    }

    /** 列表与计数共用的条件构造：mineOnly=false 含「上架中的 + 我自己上架的（含已下架）」。 */
    private QueryWrapper<MarketItem> listWrapper(String uid, String type, String keyword,
                                                 String tag, boolean mineOnly) {
        QueryWrapper<MarketItem> w = new QueryWrapper<>();
        if (type != null && !type.isBlank()){ w.eq("item_type", type.trim()); }
        if (mineOnly) {
            w.eq("author_uid", uid);
        } else {
            w.and(q -> q.eq("status", MarketItem.STATUS_ONLINE).or().eq("author_uid", uid));
        }
        String k = keyword == null ? "" : keyword.trim();
        if (!k.isEmpty()) {
            w.and(q -> q.like("name", k).or().like("summary", k).or().like("tags", k));
        }
        if (tag != null && !tag.isBlank()){ w.like("tags", tag.trim()); }
        return w;
    }

    /** 详情：元信息 + 详细介绍 + 内容预览（skill=SKILL.md 原文；agent/workflow/mcp=载荷 JSON，装前可审阅）。 */
    public MarketDetailVo detail(String uid, String id) {
        MarketItem item = requireViewable(uid, id);
        Map<String, String> names = authorNames(Set.of(item.getAuthorUid()));
        MarketItemVo base = view(item, installsOf(uid, Set.of(id)).get(id), names, uid);
        MarketItemVo enriched = enrichMcpViews(uid, List.of(base), List.of(item)).get(0);
        boolean skill = MarketItem.TYPE_SKILL.equals(item.getItemType());
        return new MarketDetailVo(
                enriched.id(), enriched.itemType(), enriched.itemKey(), enriched.name(), enriched.summary(),
                enriched.tags(), enriched.version(), enriched.status(), enriched.online(),
                enriched.installCount(), enriched.updateTime(), enriched.authorUid(), enriched.authorName(),
                enriched.mine(), enriched.installed(), enriched.installedVersion(), enriched.hasUpdate(),
                item.getDescription(),
                skill ? readSkillMdFromPayload(item) : null,
                skill ? skillFiles(item) : null,
                skill ? null : prettyPayload(item),
                enriched.url(), enriched.mcpType(), enriched.requiresAuth(), enriched.mcpState());
    }

    // ==================== 上架 ====================

    /**
     * 上架（三类型）：skill=自己安装的技能（ref=技能名）；agent=自己可管理的智能体（ref=agentId）；
     * workflow=自己可管理的工作流（ref=workflowId）。
     * <p>同一作者同 item_type + item_key 重复上架 = 更新同一条（快照覆盖、重新上架）。
     * 更新要求内容指纹真的变化，并且必须填写「这次改了什么」——装过的人会看到这段说明；
     * 只改卡片文案请走 {@link #updateMeta}，不会产生新版本。</p>
     */
    /** 市场上架载荷：用户/类型/引用 + 卡片文案 + 版本与发布说明。 */
    public record PublishReq(String uid, String type, String ref, String summary, String description,
                             String tags, String version, String releaseNote) {
    }

    public MarketItemVo publish(PublishReq req) {
        String uid = req.uid();
        String type = req.type();
        String ref = req.ref();
        String summary = req.summary();
        String description = req.description();
        String tags = req.tags();
        String version = req.version();
        String releaseNote = req.releaseNote();
        String t = MarketCodecs.normalizeType(type);
        String itemKey;
        String name;
        String defaultSummary;
        byte[] payload;
        String payloadExt;
        switch (t) {
            case MarketItem.TYPE_SKILL -> {
                UserSkillStore.InstalledSkill meta = skillStore.find(uid, ref);
                if (meta == null) {
                    throw new BizException("技能不存在，或不是你安装的技能：" + ref
                            + "（内置技能随版本分发人人都有，无需上架；工作区技能请在对话里另存后再上架）");
                }
                itemKey = meta.name();
                name = MarketCodecs.clean(meta.name(), MAX_NAME, "展示名");
                defaultSummary = meta.description();
                payloadExt = ".zip";
                payload = skillZipBytes(uid, meta.name());
            }
            case MarketItem.TYPE_AGENT -> {
                Agent a = agentService.resolveForTurn(ref, null);
                if (a == null){ throw new BizException(404, "智能体不存在或对当前用户不可见"); }
                if (!agentService.manageable(a)){ throw new BizException("只能上架自己可管理的智能体"); }
                itemKey = a.getName();
                name = MarketCodecs.clean(a.getName(), MAX_NAME, "展示名");
                defaultSummary = a.getDescription();
                payloadExt = ".json";
                payload = agentPayloadJson(uid, a).getBytes(StandardCharsets.UTF_8);
            }
            case MarketItem.TYPE_WORKFLOW -> {
                Workflow wf = workflowService.requireManage(ref);
                itemKey = wf.getName();
                name = MarketCodecs.clean(wf.getName(), MAX_NAME, "展示名");
                defaultSummary = wf.getDescription();
                payloadExt = ".json";
                payload = workflowPayloadJson(wf.getName(), wf.getDescription(), wf.getDsl())
                        .getBytes(StandardCharsets.UTF_8);
            }
            default -> throw new BizException("暂不支持该物品类型：" + type);
        }
        String finalSummary = MarketCodecs.clean(summary == null || summary.isBlank()
                ? defaultSummary : summary.trim(), MAX_SUMMARY, "简介");
        String finalVersion = resolveVersion(uid, t, ref, version);
        String finalTags = MarketCodecs.normalizeTags(tags);

        MarketItem item = itemMapper.selectOne(new QueryWrapper<MarketItem>()
                .eq("item_type", t)
                .eq("item_key", itemKey)
                .eq("author_uid", uid));
        boolean update = item != null;
        String previousHash = update ? MarketCodecs.normalizeHash(item.getContentHash()) : null;
        if (item == null){ item = new MarketItem(); }
        if (!update) {
            item.setId(UUID.randomUUID().toString().replace("-", ""));
            item.setItemType(t);
            item.setItemKey(itemKey);
            item.setAuthorUid(uid);
            item.setInstallCount(0);
        }
        item.setName(name);
        item.setSummary(finalSummary);
        // 重新上架时前端可能没带回详细介绍（详情拉取失败/未改动）：保留库里原文，避免一次发布把介绍清空
        if (description != null){ item.setDescription(description.trim()); }
        else if (!update){ item.setDescription(""); }
        item.setTags(finalTags);
        item.setVersion(finalVersion);
        item.setStatus(MarketItem.STATUS_ONLINE);
        // 快照先落位再写库：库里路径永远指向存在的文件；写库失败留下的孤儿文件会被下次同 id 上架覆盖
        String rel = t + "/" + item.getId() + payloadExt;
        writePayloadBytes(payload, rel);
        item.setPayloadPath(rel);
        // 内容指纹：徽标只认内容变化，不认版本号（版本号纯展示）。
        // 技能 zip 对同一份技能字节确定（文件按名排序、条目时间取 mtime），内容没变指纹就不变
        String hash = MarketCodecs.sha256Of(payload);
        item.setContentHash(hash);
        String note = releaseNote == null ? "" : releaseNote.trim();
        if (note.length() > MAX_RELEASE_NOTE) {
            throw new BizException("发布说明过长（最多 " + MAX_RELEASE_NOTE + " 字）");
        }
        if (update) {
            // 内容没变 = 这次上架不会产生任何新东西：拦下来并指路「编辑信息」，避免版本历史被空更新刷屏
            if (Objects.equals(previousHash, hash)) {
                throw new BizException("内容没有变化，未生成新版本；只改简介或标签请用「编辑信息」");
            }
            if (note.isEmpty()) {
                throw new BizException("请填写这次改了什么，装过的人会看到这段说明");
            }
        }
        final MarketItem target = item;
        final String targetKey = itemKey;
        final boolean isUpdate = update;
        final String release = note;
        MarketItem saved = tx.execute(status -> {
            if (isUpdate) {
                itemMapper.updateById(target);
            } else {
                itemMapper.insert(target);
            }
            recordVersion(target, isUpdate ? release : (release.isEmpty() ? "首次上架" : release));
            audit.record("[AUDIT] 市场上架 uid={} item={} type={} key={} version={} update={}",
                    uid, target.getId(), t, targetKey, finalVersion, isUpdate);
            return target;
        });
        return view(saved, null, Map.of(), uid);
    }

    /**
     * MCP 目录条目上架（<b>仅管理员</b>）：没有 ref 概念，管理员直接登记服务地址——
     * 不允许普通用户上架（目录面向全员展示，会变成内网地址外泄与 SSRF 放大面）。
     * <p>payload 只存 {@code {name, url, type, requiresAuth}}，<b>永不收凭据</b>（headers 由安装人
     * 在 MCP 页自行补充）；条目统一 {@code author_uid=system}（平台官方），重复保存同名 = 更新同一条。
     */
    @Transactional(rollbackFor = Exception.class)
    public MarketItemVo publishMcp(String uid, Map<String, Object> body) {
        if (!isAdmin()){ throw new BizException(403, "MCP 目录仅平台管理员可维护"); }
        String name = MarketCodecs.str(body, "name");
        String url = MarketCodecs.str(body, "url");
        String mcpType = McpServerRules.normalizeType(MarketCodecs.str(body, "mcpType"));
        McpServerRules.validate(name, url);
        boolean requiresAuth = Boolean.TRUE.equals(body.get("requiresAuth"))
                || "true".equalsIgnoreCase(String.valueOf(body.get("requiresAuth")));
        String summary = MarketCodecs.clean(MarketCodecs.str(body, "summary"), MAX_SUMMARY, "简介");
        String finalTags = MarketCodecs.normalizeTags(MarketCodecs.str(body, "tags"));
        String version = resolveVersion(uid, MarketItem.TYPE_MCP, name, MarketCodecs.str(body, "version"));

        JSONObject payload = new JSONObject();
        payload.put("name", name);
        payload.put("url", url.trim());
        payload.put("type", mcpType);
        payload.put("requiresAuth", requiresAuth);
        byte[] payloadBytes = payload.toJSONString().getBytes(StandardCharsets.UTF_8);

        // 目录条目统一挂官方名下：同一服务名重复保存 = 更新同一条（与官方模板种子同口径）
        MarketItem item = itemMapper.selectOne(new QueryWrapper<MarketItem>()
                .eq("item_type", MarketItem.TYPE_MCP)
                .eq("item_key", name)
                .eq("author_uid", MarketItem.AUTHOR_SYSTEM));
        boolean update = item != null;
        String previousHash = update ? MarketCodecs.normalizeHash(item.getContentHash()) : null;
        if (item == null){ item = new MarketItem(); }
        if (!update) {
            item.setId(UUID.randomUUID().toString().replace("-", ""));
            item.setItemType(MarketItem.TYPE_MCP);
            item.setItemKey(name);
            item.setAuthorUid(MarketItem.AUTHOR_SYSTEM);
            item.setInstallCount(0);
        }
        item.setName(name);
        item.setSummary(summary);
        item.setDescription(MarketCodecs.str(body, "description") == null ? ""
                : MarketCodecs.str(body, "description").trim());
        item.setTags(finalTags);
        item.setVersion(version);
        item.setStatus(MarketItem.STATUS_ONLINE);
        String rel = MarketItem.TYPE_MCP + "/" + item.getId() + ".json";
        writePayloadBytes(payloadBytes, rel);
        item.setPayloadPath(rel);
        String hash = MarketCodecs.sha256Of(payloadBytes);
        item.setContentHash(hash);
        if (update) {
            itemMapper.updateById(item);
        } else {
            itemMapper.insert(item);
        }
        // 目录条目不参与更新聚合，但版本历史仍留痕：管理员改了地址/传输类型时可回看
        if (!update || !Objects.equals(previousHash, hash)) {
            recordVersion(item, update ? "目录信息更新" : "首次登记");
        }
        audit.record("[AUDIT] 市场 MCP 目录{} uid={} item={} key={} url={} update={}",
                update ? "更新" : "上架", uid, item.getId(), name, url, update);
        return view(itemMapper.selectById(item.getId()), null, Map.of(), uid);
    }

    /** MCP 目录安装：落安装人自己的 {@code c_ai_user_mcp}（安装即复制）并后台连接；重名/超限走既有失败语义。 */
    private UserMcp installMcp(String uid, MarketItem item) {
        JSONObject payload = payloadJson(item);
        String name = MarketCodecs.str(payload, "name");
        String url = MarketCodecs.str(payload, "url");
        McpServerRules.validate(name, url);
        List<UserMcp> mine = userMcpMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<UserMcp>()
                        .eq(UserMcp::getUid, uid));
        // 同名先判（优先级高于配额）：同名同址=已装过，同名不同址=不静默改写用户自己的配置
        for (UserMcp row : mine) {
            if (name.equals(row.getName())) {
                if (url.equals(row.getUrl())) {
                    throw new BizException("该服务已在你的 MCP 列表里（同名同址），无需重复安装");
                }
                throw new BizException("已存在同名 MCP 服务（" + name + "）；目录不会覆盖你的配置，"
                        + "请到「MCP 外部工具」改名或删除后再安装");
            }
        }
        if (mine.size() >= McpServerRules.MAX_SERVERS_PER_USER) {
            throw new BizException("已达上限（每人最多 " + McpServerRules.MAX_SERVERS_PER_USER + " 个 MCP 服务）");
        }
        UserMcp row = new UserMcp();
        row.setId(UUID.randomUUID().toString());
        row.setUid(uid);
        row.setScope(UserMcp.SCOPE_PERSONAL);
        row.setName(name);
        row.setUrl(url);
        row.setType(McpServerRules.normalizeType(MarketCodecs.str(payload, "type")));
        row.setEnabled(1);
        userMcpMapper.insert(row);
        mcpClientService.refresh(uid); // 增量对齐：只连这一个新服务，其余连接不动
        audit.record("[AUDIT] 市场 MCP 安装 uid={} item={} key={} mcpId={}", uid, item.getId(), name, row.getId());
        return row;
    }

    /**
     * MCP 条目的视图增强：下发 url / 传输类型 / 是否需认证 / 安装四态
     * （installed 同名同址已装 &gt; name_conflict 同名不同址 &gt; quota_full 配额满 &gt; 可安装）。
     * 状态由后端随列表返回，前端不做本地猜测，避免多端口径不一致。
     */
    private List<MarketItemVo> enrichMcpViews(String uid, List<MarketItemVo> views, List<MarketItem> items) {
        boolean hasMcp = items.stream().anyMatch(i -> MarketItem.TYPE_MCP.equals(i.getItemType()));
        if (!hasMcp){ return views; }
        List<UserMcp> mine = userMcpMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<UserMcp>()
                        .eq(UserMcp::getUid, uid));
        Map<String, String> mineUrlByName = new LinkedHashMap<>();
        for (UserMcp row : mine){ mineUrlByName.put(row.getName(), row.getUrl()); }
        List<MarketItemVo> out = new ArrayList<>(views.size());
        for (int i = 0; i < items.size(); i++) {
            MarketItem item = items.get(i);
            MarketItemVo base = views.get(i);
            if (!MarketItem.TYPE_MCP.equals(item.getItemType())) {
                out.add(base);
                continue;
            }
            JSONObject payload;
            try {
                payload = payloadJson(item);
            } catch (Exception e) {
                // 载荷损坏不让整页炸：缺 url 的条目前端按「目录条目异常」展示，安装时 fail-loud
                out.add(withMcp(base, null, null, null, "broken"));
                continue;
            }
            out.add(withMcp(base,
                    MarketCodecs.str(payload, "url"),
                    McpServerRules.normalizeType(MarketCodecs.str(payload, "type")),
                    Boolean.TRUE.equals(payload.get("requiresAuth")),
                    MarketCodecs.mcpState(MarketCodecs.str(payload, "name"), MarketCodecs.str(payload, "url"),
                            mineUrlByName, mine.size())));
        }
        return out;
    }

    /** 把 MCP 专属四键补到行视图上（其余字段原样）。 */
    private static MarketItemVo withMcp(MarketItemVo base, String url, String mcpType,
                                        Boolean requiresAuth, String mcpState) {
        return new MarketItemVo(base.id(), base.itemType(), base.itemKey(), base.name(), base.summary(),
                base.tags(), base.version(), base.status(), base.online(), base.installCount(),
                base.updateTime(), base.authorUid(), base.authorName(), base.mine(), base.installed(),
                base.installedVersion(), base.hasUpdate(), url, mcpType, requiresAuth, mcpState);
    }

    // ==================== 安装 ====================

    /**
     * 一键安装（安装即复制）：
     * <ul>
     *   <li>skill：快照 zip → 本人技能目录（与上传 zip 同校验链），同名时按 overwrite 决定是否整包替换；</li>
     *   <li>agent / workflow：<b>每次安装都是新建一份</b>（fork），无同名冲突概念，overwrite 不参与；
     *       智能体模板里的引用（知识库 / MCP / 技能 / 绑定工作流）按安装人权限裁剪，逐项告警放进 warnings。</li>
     *   <li>mcp：落一条安装人自己的 c_ai_user_mcp（只含地址与传输类型，凭据由安装人后续补充），
     *       同名同址拒绝重复安装、同名不同址拒绝静默覆盖，超限走每人 10 个的既有配额。</li>
     * </ul>
     */
    public MarketInstallVo install(String uid, String id, boolean overwrite) {
        MarketItem item = requireVisible(uid, id);
        List<String> warnings = new ArrayList<>();
        MarketItemVo base;
        String skillName = null;
        String workflowId = null;
        String workflowName = null;
        String agentId = null;
        String agentName = null;
        String mcpName = null;
        switch (Objects.requireNonNullElse(item.getItemType(), MarketItem.TYPE_SKILL)) {
            case MarketItem.TYPE_SKILL -> {
                Path zip = payloadOf(item);
                UserSkillStore.InstalledSkill skill = skillStore.installZipFile(uid, zip,
                        null, overwrite, new LinkedHashSet<>(skillRepository.builtinNames()));
                base = finishInstall(uid, item, overwrite
                        ? MarketInstallLog.ACTION_UPDATE : MarketInstallLog.ACTION_INSTALL);
                skillName = skill.name();
            }
            case MarketItem.TYPE_WORKFLOW -> {
                JSONObject payload = payloadJson(item);
                Workflow wf = workflowService.create(
                        MarketCodecs.str(payload, "name"), MarketCodecs.str(payload,
                                "description"), MarketCodecs.str(payload, "dsl"));
                base = finishInstall(uid, item, MarketInstallLog.ACTION_COPY);
                workflowId = wf.getId();
                workflowName = wf.getName();
            }
            case MarketItem.TYPE_AGENT -> {
                JSONObject payload = payloadJson(item);
                Agent created = forkAgent(uid, payload, warnings);
                base = finishInstall(uid, item, MarketInstallLog.ACTION_COPY);
                agentId = created.getId();
                agentName = created.getName();
            }
            case MarketItem.TYPE_MCP -> {
                UserMcp row = installMcp(uid, item);
                base = finishInstall(uid, item, MarketInstallLog.ACTION_INSTALL);
                mcpName = row.getName();
            }
            default -> throw new BizException("暂不支持该物品类型：" + item.getItemType());
        }
        return MarketInstallVo.of(base, new MarketInstallVo.InstallRefs(
                skillName, workflowId, workflowName, agentId, agentName, mcpName, warnings));
    }

    /** 安装收尾：落安装记录（记当前指纹）+ 安装流水 + 计数 + 视图；失败路径不会走到这里（不留「装过」痕迹）。 */
    private MarketItemVo finishInstall(String uid, MarketItem item, String action) {
        installMapper.delete(new QueryWrapper<MarketInstall>()
                .eq("uid", uid).eq("item_id", item.getId()));
        MarketInstall rec = new MarketInstall();
        rec.setUid(uid);
        rec.setItemId(item.getId());
        rec.setItemType(item.getItemType());
        rec.setVersion(item.getVersion());
        rec.setContentHash(item.getContentHash());
        installMapper.insert(rec);
        itemMapper.update(null, new UpdateWrapper<MarketItem>()
                .eq("id", item.getId()).setSql("install_count = install_count + 1"));
        // 趋势/最近安装人是次级观测：写失败只告警，不回滚已经成功的复制（文件侧也无法回滚）
        try {
            MarketInstallLog entry = new MarketInstallLog();
            entry.setItemId(item.getId());
            entry.setUid(uid);
            entry.setItemType(item.getItemType());
            entry.setVersion(item.getVersion());
            entry.setContentHash(item.getContentHash());
            entry.setAction(action);
            entry.setCreateTime(LocalDateTime.now());
            installLogMapper.insert(entry);
        } catch (Exception e) {
            log.warn("[MARKET] 安装流水写入失败 uid={} item={}: {}", uid, item.getId(), e.toString());
        }
        audit.record("[AUDIT] 市场安装 uid={} item={} type={} key={} version={} action={}",
                uid, item.getId(), item.getItemType(), item.getItemKey(), item.getVersion(), action);
        return view(item, rec, Map.of(), uid);
    }

    /**
     * 应用模板 → 安装人自己的新智能体：引用按安装人权限裁剪、逐项写进 warnings——
     * 装完的东西必须「在这台机器上真的能跑」，而不是带着一串断链引用静默降级。
     */
    private Agent forkAgent(String uid, JSONObject payload, List<String> warnings) {
        JSONObject cfg = payload.getJSONObject("agent");
        if (cfg == null || cfg.isEmpty()){ throw new BizException("物品包损坏（缺少智能体配置），请联系作者重新上架"); }
        // 知识库：装的人可读才保留；全数不可见时清空（=回落默认知识库，见 c_ai_agent.knowledge_base_ids 语义）
        String kbIds = MarketCodecs.str(cfg, "knowledgeBaseIds");
        if (kbIds != null && !kbIds.isBlank()) {
            List<String> keep = new ArrayList<>();
            List<String> dropped = new ArrayList<>();
            ResourceVisibilityService.Principal p = principalOf(uid);
            for (String kbId : MarketCodecs.splitCsv(kbIds)) {
                KnowledgeBase kb = kbMapper.selectById(kbId);
                if (kb != null && visibility.canReadBuiltinKb(p, kb.getBuiltin(), kb.getCreatedBy())) {
                    keep.add(kbId);
                } else {
                    dropped.add(kb != null ? kb.getName() : kbId);
                }
            }
            if (!dropped.isEmpty()) {
                warnings.add("知识库未保留（无权限或已删除）：" + String.join("、", dropped)
                        + (keep.isEmpty() ? "；检索范围已回落默认知识库" : ""));
            }
            cfg.put("knowledgeBaseIds", keep.isEmpty() ? null : String.join(",", keep));
        }
        // MCP：装的人登记过同名 Server 才保留（MCP 配置按用户隔离，引用断链不如明确剔除）
        String mcps = MarketCodecs.str(cfg, "mcps");
        if (mcps != null && !mcps.isBlank()) {
            Set<String> mine = userMcpMapper.selectList(new LambdaQueryWrapper<UserMcp>()
                            .eq(UserMcp::getUid, uid))
                    .stream().map(UserMcp::getName).collect(Collectors.toSet());
            List<String> keep = new ArrayList<>();
            List<String> dropped = new ArrayList<>();
            for (String n : MarketCodecs.splitCsv(mcps)) {
                if (mine.contains(n)){ keep.add(n); }
                else { dropped.add(n); }
            }
            if (!dropped.isEmpty()) {
                warnings.add("MCP 未保留（你未登记同名 Server）：" + String.join("、", dropped));
            }
            cfg.put("mcps", keep.isEmpty() ? "" : String.join(",", keep));
        }
        // 技能：引用保留但缺装的提示（技能的获得渠道就是技能市场，装上即生效）
        String skills = MarketCodecs.str(cfg, "skills");
        if (skills != null && !skills.isBlank()) {
            Set<String> mine = new LinkedHashSet<>(skillRepository.builtinNames());
            for (UserSkillStore.InstalledSkill s : skillStore.list(uid)){ mine.add(s.name()); }
            List<String> missing = MarketCodecs.splitCsv(skills).stream()
                    .filter(n -> !mine.contains(n)).collect(Collectors.toList());
            if (!missing.isEmpty()) {
                warnings.add("技能未安装（装上后引用即生效，可在技能市场找找）：" + String.join("、", missing));
            }
        }
        // 快照键与 AgentService.create(toEntity) 的 body 口径一致；权限档位原样保留——
        // 超出平台上限时运行时钳制（与作者本人跑起来的行为一致，见 PermissionPolicyResolver）
        return agentService.create(cfg);
    }

    // ==================== 管理：状态 / 删除 ====================

    /** 上架人/管理员：上下架。下架后列表不可见、安装被拒；已装副本不受影响。 */
    public MarketItemVo setStatus(String uid, String id, boolean online) {
        MarketItem item = requireManageable(uid, id);
        itemMapper.update(null, new UpdateWrapper<MarketItem>()
                .eq("id", id).set("status", online ? MarketItem.STATUS_ONLINE : MarketItem.STATUS_OFFLINE));
        audit.record("[AUDIT] 市场{} uid={} item={}", online ? "上架" : "下架", uid, id);
        return view(itemMapper.selectById(id), null, Map.of(), uid);
    }

    /** 上架人/管理员：删除条目（连快照与安装记录；已装进别人目录的技能副本动不了，也不该动）。 */
    @Transactional(rollbackFor = Exception.class)
    public void delete(String uid, String id) {
        MarketItem item = requireManageable(uid, id);
        if (MarketItem.AUTHOR_SYSTEM.equals(item.getAuthorUid())) {
            throw new BizException("官方条目不可删除；不需要时请下架（下架后不再展示，历史安装不受影响）");
        }
        itemMapper.deleteById(id);
        installMapper.delete(new QueryWrapper<MarketInstall>().eq("item_id", id));
        versionMapper.delete(new QueryWrapper<MarketVersion>().eq("item_id", id));
        installLogMapper.delete(new QueryWrapper<MarketInstallLog>().eq("item_id", id));
        try {
            Files.deleteIfExists(payloadOf(item));
        } catch (IOException e) {
            log.warn("[MARKET] 快照删除失败 item={}: {}", id, e.toString());
        }
        audit.record("[AUDIT] 市场删除 uid={} item={}", uid, id);
    }

    /** 下载快照包（装前留档/离线分发）：可见即可下（市场物品本身是公开内容）。 */
    public Path payloadZip(String uid, String id) {
        MarketItem item = requireVisible(uid, id);
        return payloadOf(item);
    }

    public MarketItem requireItem(String id) {
        MarketItem item = id == null || id.isBlank() ? null : itemMapper.selectById(id.trim());
        if (item == null){ throw new BizException("市场物品不存在，可能已被作者删除"); }
        return item;
    }

    // ==================== 内部 ====================

    /** 可见性：上架中，或者是我上架的，或者我是管理员。 */
    private MarketItem requireVisible(String uid, String id) {
        MarketItem item = requireItem(id);
        if (!MarketItem.STATUS_ONLINE.equals(item.getStatus())
                && !uid.equals(item.getAuthorUid()) && !isAdmin()) {
            throw new BizException("该物品已下架");
        }
        return item;
    }

    /**
     * 可查看：在上架可见性之外，放宽「装过的人」。
     * 作者下架后，已装副本仍归使用者，详情与版本历史要能回看；但安装/下载仍走 {@link #requireVisible}。
     */
    private MarketItem requireViewable(String uid, String id) {
        MarketItem item = requireItem(id);
        if (MarketItem.STATUS_ONLINE.equals(item.getStatus())
                || uid.equals(item.getAuthorUid()) || isAdmin()) {
            return item;
        }
        if (installsOf(uid, Set.of(id)).get(id) != null){ return item; }
        throw new BizException("该物品已下架");
    }

    /** 可管理：作者本人或管理员。 */
    private MarketItem requireManageable(String uid, String id) {
        MarketItem item = requireItem(id);
        if (!uid.equals(item.getAuthorUid()) && !isAdmin()) {
            throw new BizException(403, "只有上架人（或管理员）可以管理该物品");
        }
        return item;
    }

    private boolean isAdmin() {
        return roleService.isAdminAny(RequestUser.roles());
    }

    private Path payloadOf(MarketItem item) {
        return payloadStore.payloadOf(item);
    }

    private void writePayloadBytes(byte[] bytes, String rel) {
        payloadStore.writePayloadBytes(bytes, rel);
    }

    /** 技能 → zip 字节（与技能页下载同一打包口径）。 */
    private byte[] skillZipBytes(String uid, String skillName) {
        return payloadStore.skillZipBytes(uid, skillName);
    }

    /** 智能体 → 应用模板载荷：配置快照（VERSION_FIELDS 白名单，剔除 fork 后必断链的引用）。 */
    private String agentPayloadJson(String uid, Agent a) {
        return payloadStore.agentPayloadJson(a);
    }

    /** 工作流 → 载荷 JSON（与 /workflow/{id}/export 同一份格式）。 */
    private String workflowPayloadJson(String name, String description, String dsl) {
        return payloadStore.workflowPayloadJson(name, description, dsl);
    }

    /** 读 JSON 载荷（agent/workflow）：文件缺失/超限/坏 JSON 都按「物品包损坏」fail-loud。 */
    private JSONObject payloadJson(MarketItem item) {
        return payloadStore.payloadJson(item);
    }

    /** 详情页的载荷预览（pretty JSON，超限截断）。 */
    private String prettyPayload(MarketItem item) {
        return payloadStore.prettyPayload(item);
    }

    /** 从快照 zip 里读 SKILL.md（详情页预览，让装的人在装前看到模型将读到的正文）。 */
    private String readSkillMdFromPayload(MarketItem item) {
        return payloadStore.readSkillMd(item);
    }

    /** 技能包内文件清单（详情页展示附件数量与名字；最多 50 条，不含目录）。 */
    private List<Map<String, Object>> skillFiles(MarketItem item) {
        return payloadStore.skillFiles(item);
    }

    /** 写一条版本历史并裁剪到最近 20 条（版本号只展示，匹配与排序用时间）。 */
    private void recordVersion(MarketItem item, String note) {
        MarketVersion v = new MarketVersion();
        v.setItemId(item.getId());
        v.setVersion(item.getVersion());
        v.setContentHash(item.getContentHash());
        v.setReleaseNote(note == null ? "" : note.trim());
        v.setReleasedAtMs(VERSION_SEQ.updateAndGet(prev -> Math.max(System.currentTimeMillis(), prev + 1)));
        v.setCreateTime(LocalDateTime.now());
        versionMapper.insert(v);
        pruneVersions(item.getId());
    }

    private void pruneVersions(String itemId) {
        List<MarketVersion> rows = versionMapper.selectList(new QueryWrapper<MarketVersion>()
                .eq("item_id", itemId).orderByDesc("released_at_ms").orderByDesc("create_time"));
        if (rows.size() <= VERSION_KEEP){ return; }
        List<String> drop = rows.subList(VERSION_KEEP, rows.size()).stream()
                .map(MarketVersion::getId).collect(Collectors.toList());
        if (!drop.isEmpty()){ versionMapper.deleteBatchIds(drop); }
    }

    /** 物品类型归一：空/未知按 skill 兜底（v1 只有技能时的旧调用不带 type）。 */

    /** 版本号：显式填的 > 技能 SKILL.md frontmatter 里的 > "1"（agent/workflow 无 frontmatter 可回落）。 */
    private String resolveVersion(String uid, String type, String ref, String override) {
        String v = override == null ? "" : override.trim();
        if (v.isEmpty() && MarketItem.TYPE_SKILL.equals(type)){ v = skillStore.versionOf(uid, ref); }
        if (v.isEmpty()){ v = "1"; }
        if (v.length() > MarketCodecs.MAX_VERSION) {
            throw new BizException("版本号过长（最多 " + MarketCodecs.MAX_VERSION + " 字符）");
        }
        return v;
    }

    /** csv 拆分（空白容忍，保序去空）。 */

    /** 安装人的身份三元组（KB 可读性判定用；角色取主角色——管理员优先，判定口径一致）。 */
    private ResourceVisibilityService.Principal principalOf(String uid) {
        User u = userMapper.selectById(uid);
        return new ResourceVisibilityService.Principal(uid,
                u == null ? null : u.getDepartmentId(),
                u == null ? "user" : userRoleService.primaryRole(uid));
    }

    /**
     * 官方工作流模板种入市场（启动期幂等）：不存在则建（默认上架中），已存在则在 DSL 变化时刷新内容
     * 与指纹——状态（含管理员下架过的）与安装计数不动。
     */
    public void seedOfficialWorkflow(String key, String name, String description, String dsl) {
        MarketItem item = itemMapper.selectOne(new QueryWrapper<MarketItem>()
                .eq("item_type", MarketItem.TYPE_WORKFLOW)
                .eq("item_key", key)
                .eq("author_uid", MarketItem.AUTHOR_SYSTEM));
        String payload = workflowPayloadJson(name, description, dsl);
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        String hash = MarketCodecs.sha256Of(bytes);
        if (item == null) {
            item = new MarketItem();
            item.setId(UUID.randomUUID().toString().replace("-", ""));
            item.setItemType(MarketItem.TYPE_WORKFLOW);
            item.setItemKey(key);
            item.setAuthorUid(MarketItem.AUTHOR_SYSTEM);
            item.setInstallCount(0);
            item.setName(name);
            item.setSummary(MarketCodecs.clean(description, MAX_SUMMARY, "简介"));
            item.setDescription(description);
            item.setTags("");
            item.setVersion("1");
            item.setStatus(MarketItem.STATUS_ONLINE);
            item.setPayloadPath(MarketItem.TYPE_WORKFLOW + "/" + item.getId() + ".json");
            writePayloadBytes(bytes, item.getPayloadPath());
            item.setContentHash(hash);
            itemMapper.insert(item);
            recordVersion(item, "平台模板");
            log.info("[MARKET] 官方模板已种入市场：{}", name);
            return;
        }
        // 已存在：DSL 没变就不动库（避免 updateTime 跳动改列表排序）；文件始终重写一份（容错孤儿删除）
        writePayloadBytes(bytes, item.getPayloadPath());
        if (!Objects.equals(MarketCodecs.normalizeHash(item.getContentHash()), hash)) {
            item.setName(name);
            item.setSummary(MarketCodecs.clean(description, MAX_SUMMARY, "简介"));
            item.setDescription(description);
            item.setContentHash(hash);
            itemMapper.updateById(item);
            recordVersion(item, "平台模板更新");
            log.info("[MARKET] 官方模板内容已刷新：{}", name);
        }
    }

    /** 标签：逗号/顿号/空白分隔 → 去重、单个 ≤32 字、总量 ≤256 字（列宽）。 */

    private Map<String, MarketInstall> installsOf(String uid, Set<String> itemIds) {
        if (itemIds.isEmpty()){ return Map.of(); }
        Map<String, MarketInstall> out = new LinkedHashMap<>();
        for (MarketInstall r : installMapper.selectList(new QueryWrapper<MarketInstall>()
                .eq("uid", uid).in("item_id", itemIds))) {
            out.put(r.getItemId(), r);
        }
        return out;
    }

    private Map<String, String> authorNames(Set<String> uids) {
        if (uids.isEmpty()){ return Map.of(); }
        Map<String, String> out = new LinkedHashMap<>();
        // 官方条目作者不在用户表，显示名固定「平台官方」（不回退裸 uid）
        if (uids.contains(MarketItem.AUTHOR_SYSTEM)){ out.put(MarketItem.AUTHOR_SYSTEM, "平台官方"); }
        // selectBatchIds 对空集合会生成 IN () 直接 SQL 语法错——整页都是官方条目时就会踩到
        Set<String> real = uids.stream()
                .filter(id -> !MarketItem.AUTHOR_SYSTEM.equals(id)).collect(Collectors.toSet());
        if (real.isEmpty()){ return out; }
        for (User u : userMapper.selectBatchIds(real)) {
            out.put(u.getUid(), u.getUsername() == null || u.getUsername().isBlank()
                    ? u.getUid() : u.getUsername());
        }
        return out;
    }

    /** 列表/详情共用的视图：元信息 + mine/installed/hasUpdate 徽标。 */
    private MarketItemVo view(MarketItem item, MarketInstall install,
                              Map<String, String> authorNames, String uid) {
        return new MarketItemVo(
                item.getId(),
                item.getItemType(),
                item.getItemKey(),
                item.getName(),
                item.getSummary(),
                item.getTags() == null || item.getTags().isBlank()
                        ? List.of() : List.of(item.getTags().split(",")),
                item.getVersion(),
                item.getStatus(),
                MarketItem.STATUS_ONLINE.equals(item.getStatus()),
                item.getInstallCount() == null ? 0 : item.getInstallCount(),
                item.getUpdateTime() == null ? null : item.getUpdateTime().toString(),
                item.getAuthorUid(),
                authorNames.getOrDefault(item.getAuthorUid(), item.getAuthorUid()),
                uid != null && uid.equals(item.getAuthorUid()),
                install != null,
                install == null ? null : install.getVersion(),
                // 「有更新」按内容指纹判定；指纹缺失（历史行/异常路径）退回版本号比对
                MarketCodecs.hasUpdate(item, install),
                null, null, null, null);
    }

    /** 空串归一成 null（指纹缺失的统一表达）。 */

    /** 文件 SHA-256（hex）。失败抛业务异常——指纹缺失会让徽标退回版本比对，宁可上架失败也不静默降级。 */
}
