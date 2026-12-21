package com.wenqu.ai.service.market;

import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.mapper.UserMcpMapper;
import com.wenqu.ai.model.MarketInstall;
import com.wenqu.ai.model.MarketItem;
import com.wenqu.ai.model.User;
import com.wenqu.ai.model.UserMcp;
import com.wenqu.ai.util.McpServerRules;
import com.wenqu.ai.vo.market.MarketItemVo;
import lombok.RequiredArgsConstructor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 市场条目视图装配：作者显示名、mine/installed/hasUpdate 徽标与 MCP 四态增强。
 * 从 {@link MarketService} 拆出，供列表/详情/发布/安装等路径共用同一份视图口径。
 */
@RequiredArgsConstructor
class MarketViewAssembler {

    private final UserMapper userMapper;
    private final UserMcpMapper userMcpMapper;
    private final MarketPayloadStore payloadStore;

    Map<String, String> authorNames(Set<String> uids) {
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
    MarketItemVo view(MarketItem item, MarketInstall install,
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

    /**
     * MCP 条目的视图增强：下发 url / 传输类型 / 是否需认证 / 安装四态
     * （installed 同名同址已装 &gt; name_conflict 同名不同址 &gt; quota_full 配额满 &gt; 可安装）。
     * 状态由后端随列表返回，前端不做本地猜测，避免多端口径不一致。
     */
    List<MarketItemVo> enrichMcpViews(String uid, List<MarketItemVo> views, List<MarketItem> items) {
        boolean hasMcp = items.stream().anyMatch(i -> MarketItem.TYPE_MCP.equals(i.getItemType()));
        if (!hasMcp){ return views; }
        List<UserMcp> mine = userMcpMapper.selectList(
                new LambdaQueryWrapper<UserMcp>().eq(UserMcp::getUid, uid));
        Map<String, String> mineUrlByName = new LinkedHashMap<>();
        for (UserMcp row : mine){ mineUrlByName.put(row.getName(), row.getUrl()); }
        List<MarketItemVo> out = new ArrayList<>(views.size());
        for (int i = 0; i < items.size(); i++) {
            out.add(enrichOne(uid, views.get(i), items.get(i), mineUrlByName, mine.size()));
        }
        return out;
    }

    private MarketItemVo enrichOne(String uid, MarketItemVo base, MarketItem item,
                                   Map<String, String> mineUrlByName, int mineSize) {
        if (!MarketItem.TYPE_MCP.equals(item.getItemType())){ return base; }
        JSONObject payload;
        try {
            payload = payloadStore.payloadJson(item);
        } catch (Exception e) {
            // 载荷损坏不让整页炸：缺 url 的条目前端按「目录条目异常」展示，安装时 fail-loud
            return withMcp(base, null, null, null, "broken");
        }
        return withMcp(base,
                MarketCodecs.str(payload, "url"),
                McpServerRules.normalizeType(MarketCodecs.str(payload, "type")),
                Boolean.TRUE.equals(payload.get("requiresAuth")),
                MarketCodecs.mcpState(MarketCodecs.str(payload, "name"), MarketCodecs.str(payload, "url"),
                        mineUrlByName, mineSize));
    }

    /** 把 MCP 专属四键补到行视图上（其余字段原样）。 */
    private static MarketItemVo withMcp(MarketItemVo base, String url, String mcpType,
                                        Boolean requiresAuth, String mcpState) {
        return new MarketItemVo(base.id(), base.itemType(), base.itemKey(), base.name(), base.summary(),
                base.tags(), base.version(), base.status(), base.online(), base.installCount(),
                base.updateTime(), base.authorUid(), base.authorName(), base.mine(), base.installed(),
                base.installedVersion(), base.hasUpdate(), url, mcpType, requiresAuth, mcpState);
    }
}
