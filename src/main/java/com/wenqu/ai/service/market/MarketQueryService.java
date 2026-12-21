package com.wenqu.ai.service.market;

import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.wenqu.ai.mapper.MarketItemMapper;
import com.wenqu.ai.mapper.MarketVersionMapper;
import com.wenqu.ai.mapper.UserMcpMapper;
import com.wenqu.ai.model.MarketInstall;
import com.wenqu.ai.model.MarketItem;
import com.wenqu.ai.model.MarketVersion;
import com.wenqu.ai.model.UserMcp;
import com.wenqu.ai.util.McpServerRules;
import com.wenqu.ai.vo.market.MarketCountsVo;
import com.wenqu.ai.vo.market.MarketDetailVo;
import com.wenqu.ai.vo.market.MarketInstalledPageVo;
import com.wenqu.ai.vo.market.MarketItemVo;
import com.wenqu.ai.vo.market.MarketMcpQuotaVo;
import com.wenqu.ai.vo.market.MarketUpdatesVo;
import com.wenqu.ai.vo.market.MarketVersionVo;
import com.wenqu.ai.vo.market.MarketVersionsVo;
import lombok.RequiredArgsConstructor;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 市场读侧查询：列表/总数/我安装的/可更新/版本历史/详情/页签计数。
 * 从 {@link MarketService} 拆出，列表、计数、徽标与分页口径集中在本类。
 */
@RequiredArgsConstructor
class MarketQueryService {

    private static final int DEFAULT_PAGE_SIZE = 24;
    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_PAGE = 10000;

    private final MarketItemMapper itemMapper;
    private final MarketVersionMapper versionMapper;
    private final UserMcpMapper userMcpMapper;
    private final MarketPayloadStore payloadStore;
    private final MarketAccessGuard guard;
    private final MarketViewAssembler viewAssembler;

    /**
     * 市场列表：上架中的物品 + 我自己上架的（含已下架，便于重新上架）。
     * 每条带 installed / hasUpdate / mine 徽标与作者显示名。
     *
     * <p>排序只接受白名单（update_time / install_count），分页在 SQL 层完成；
     * 越界参数按默认值收口，避免把前端传来的任意值拼进 LIMIT。</p>
     */
    List<MarketItemVo> list(MarketService.ListReq req) {
        String uid = req.uid();
        String type = req.type();
        String keyword = req.keyword();
        String tag = req.tag();
        boolean mineOnly = req.mineOnly();
        String sort = req.sort();
        int page = req.page();
        int pageSize = req.pageSize();
        QueryWrapper<MarketItem> w = listWrapper(uid, type, keyword, tag, mineOnly);
        String sortCol = MarketCodecs.sortColumn(sort);
        w.orderByDesc(sortCol);
        if (!"update_time".equals(sortCol)){ w.orderByDesc("update_time"); }
        int size = pageSize <= 0 ? DEFAULT_PAGE_SIZE : Math.min(pageSize, MAX_PAGE_SIZE);
        int current = Math.max(1, Math.min(page, MAX_PAGE));
        w.last("LIMIT " + size + " OFFSET " + (long) (current - 1) * size);
        List<MarketItem> items = itemMapper.selectList(w);

        Map<String, MarketInstall> installed = guard.installsOf(uid,
                items.stream().map(MarketItem::getId).collect(Collectors.toSet()));
        Map<String, String> authorNames = viewAssembler.authorNames(items.stream()
                .map(MarketItem::getAuthorUid).collect(Collectors.toSet()));
        List<MarketItemVo> views = items.stream()
                .map(i -> viewAssembler.view(i, installed.get(i.getId()), authorNames, uid))
                .collect(Collectors.toList());
        return viewAssembler.enrichMcpViews(uid, views, items);
    }

    /** 列表总数（与列表同筛选条件；排序与分页不参与）。 */
    long total(String uid, String type, String keyword, String tag, boolean mineOnly) {
        return itemMapper.selectCount(listWrapper(uid, type, keyword, tag, mineOnly));
    }

    /**
     * 我安装的：安装记录 join 现存条目，按最近一次安装时间倒序。
     * <p>个人安装量小，筛选与分页在内存完成；条目被删除时安装记录已随删除清理，不会出现幽灵行。</p>
     */
    MarketInstalledPageVo installed(String uid, String type, String keyword, int page, int pageSize) {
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
        Map<String, String> names = viewAssembler.authorNames(rows.stream()
                .map(MarketItem::getAuthorUid).collect(Collectors.toSet()));
        List<MarketItemVo> views = rows.stream()
                .map(i -> viewAssembler.view(i, recs.get(i.getId()), names, uid))
                .collect(Collectors.toList());
        return new MarketInstalledPageVo(viewAssembler.enrichMcpViews(uid, views, rows),
                matched.size(), current, size, null);
    }

    /**
     * 可更新清单：已装、条目仍上架中且内容指纹变化。
     * MCP 没有覆盖更新动作（目录只负责首次接入），不参与更新与批量更新。
     */
    MarketUpdatesVo updates(String uid) {
        List<InstalledEntry> entries = installedEntries(uid).stream()
                .filter(e -> MarketCodecs.isUpdatable(e.item, e.rec))
                .collect(Collectors.toList());
        List<MarketItem> rows = entries.stream().map(e -> e.item).collect(Collectors.toList());
        Map<String, MarketInstall> recs = new LinkedHashMap<>();
        for (InstalledEntry e : entries){ recs.put(e.item.getId(), e.rec); }
        Map<String, String> names = viewAssembler.authorNames(rows.stream()
                .map(MarketItem::getAuthorUid).collect(Collectors.toSet()));
        List<MarketItemVo> views = rows.stream()
                .map(i -> viewAssembler.view(i, recs.get(i.getId()), names, uid))
                .collect(Collectors.toList());
        return new MarketUpdatesVo(views, views.size());
    }

    /**
     * 版本历史 + 已装版本之后的新说明（更新弹窗用）。
     * <p>匹配用内容指纹而不是版本号：作者忘升版本号时仍能正确切出「装后新增的说明」。</p>
     */
    MarketVersionsVo versions(String uid, String id) {
        guard.requireViewable(uid, id);
        List<MarketVersion> rows = versionMapper.selectList(new QueryWrapper<MarketVersion>()
                .eq("item_id", id).orderByDesc("released_at_ms").orderByDesc("create_time"));
        MarketInstall rec = guard.installsOf(uid, Set.of(id)).get(id);
        String installedHash = rec == null ? null : MarketCodecs.normalizeHash(rec.getContentHash());
        int installedIndex = findInstalledIndex(rows, installedHash);
        boolean matched = installedIndex >= 0;
        List<MarketVersion> fresh = matched ? rows.subList(0, installedIndex) : rows;
        return new MarketVersionsVo(versionVos(rows), versionVos(fresh), matched);
    }

    private static int findInstalledIndex(List<MarketVersion> rows, String installedHash) {
        if (installedHash == null){ return -1; }
        for (int i = 0; i < rows.size(); i++) {
            if (installedHash.equals(MarketCodecs.normalizeHash(rows.get(i).getContentHash()))) {
                return i;
            }
        }
        return -1;
    }

    private static List<MarketVersionVo> versionVos(List<MarketVersion> rows) {
        return rows.stream()
                .map(v -> new MarketVersionVo(v.getVersion(), v.getReleaseNote(),
                        v.getCreateTime() == null ? null : v.getCreateTime().toString()))
                .toList();
    }

    /** 详情：元信息 + 详细介绍 + 内容预览（skill=SKILL.md 原文；agent/workflow/mcp=载荷 JSON，装前可审阅）。 */
    MarketDetailVo detail(String uid, String id) {
        MarketItem item = guard.requireViewable(uid, id);
        Map<String, String> names = viewAssembler.authorNames(Set.of(item.getAuthorUid()));
        MarketItemVo base = viewAssembler.view(item, guard.installsOf(uid, Set.of(id)).get(id), names, uid);
        MarketItemVo enriched = viewAssembler.enrichMcpViews(uid, List.of(base), List.of(item)).get(0);
        boolean skill = MarketItem.TYPE_SKILL.equals(item.getItemType());
        return new MarketDetailVo(
                enriched.id(), enriched.itemType(), enriched.itemKey(), enriched.name(), enriched.summary(),
                enriched.tags(), enriched.version(), enriched.status(), enriched.online(),
                enriched.installCount(), enriched.updateTime(), enriched.authorUid(), enriched.authorName(),
                enriched.mine(), enriched.installed(), enriched.installedVersion(), enriched.hasUpdate(),
                item.getDescription(),
                skill ? payloadStore.readSkillMd(item) : null,
                skill ? payloadStore.skillFiles(item) : null,
                skill ? null : payloadStore.prettyPayload(item),
                enriched.url(), enriched.mcpType(), enriched.requiresAuth(), enriched.mcpState());
    }

    /** 下载快照包（装前留档/离线分发）：可见即可下（市场物品本身是公开内容）。 */
    Path payloadZip(String uid, String id) {
        MarketItem item = guard.requireVisible(uid, id);
        return payloadStore.payloadOf(item);
    }

    /**
     * 页签计数：三个类型页签各数自己那一类，「我的上架」跨类型。
     * 计数不能跟着当前页签的类型过滤，否则切页签时三个角标会全变成同一类物品的数量。
     * 与列表共用关键词/标签条件；不套列表的条数上限，因此列表被截断时计数仍是全量。
     */
    MarketCountsVo counts(String uid, String keyword, String tag) {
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
                new LambdaQueryWrapper<UserMcp>().eq(UserMcp::getUid, uid));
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

    private List<InstalledEntry> installedEntries(String uid) {
        List<MarketInstall> recs = guard.installsOfList(uid);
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
                            new LambdaQueryWrapper<UserMcp>().eq(UserMcp::getUid, uid))) {
                        mcpUrlByName.put(row.getName(), row.getUrl());
                    }
                }
                if (!mcpInstalled(item, mcpUrlByName)){ continue; }
            }
            out.add(new InstalledEntry(item, rec));
        }
        return out;
    }

    /** MCP 条目是否仍与用户侧真实配置一致（名称与地址都匹配才继续算已安装） */
    private boolean mcpInstalled(MarketItem item, Map<String, String> mcpUrlByName) {
        String name;
        String url;
        try {
            JSONObject payload = payloadStore.payloadJson(item);
            name = MarketCodecs.str(payload, "name");
            url = MarketCodecs.str(payload, "url");
        } catch (RuntimeException e) {
            return false;
        }
        return name != null && url != null && url.equals(mcpUrlByName.get(name));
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
}
