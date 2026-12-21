package com.wenqu.ai.service.market;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.MarketInstallMapper;
import com.wenqu.ai.mapper.MarketItemMapper;
import com.wenqu.ai.model.MarketInstall;
import com.wenqu.ai.model.MarketItem;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.wenqu.ai.service.org.RoleService;

/**
 * 市场条目的可见性/可管理性判定与安装记录查询。
 * 从 {@link MarketService} 拆出：读写协作者共用同一套准入口径与安装记录映射。
 */
@RequiredArgsConstructor
class MarketAccessGuard {

    private final MarketItemMapper itemMapper;
    private final MarketInstallMapper installMapper;
    private final RoleService roleService;

    public MarketItem requireItem(String id) {
        MarketItem item = id == null || id.isBlank() ? null : itemMapper.selectById(id.trim());
        if (item == null){ throw new BizException("市场物品不存在，可能已被作者删除"); }
        return item;
    }

    /** 可见性：上架中，或者是我上架的，或者我是管理员。 */
    MarketItem requireVisible(String uid, String id) {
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
    MarketItem requireViewable(String uid, String id) {
        MarketItem item = requireItem(id);
        if (MarketItem.STATUS_ONLINE.equals(item.getStatus())
                || uid.equals(item.getAuthorUid()) || isAdmin()) {
            return item;
        }
        if (installsOf(uid, Set.of(id)).get(id) != null){ return item; }
        throw new BizException("该物品已下架");
    }

    /** 可管理：作者本人或管理员。 */
    MarketItem requireManageable(String uid, String id) {
        MarketItem item = requireItem(id);
        if (!uid.equals(item.getAuthorUid()) && !isAdmin()) {
            throw new BizException(403, "只有上架人（或管理员）可以管理该物品");
        }
        return item;
    }

    boolean isAdmin() {
        return roleService.isAdminAny(RequestUser.roles());
    }

    /** 某用户的全部安装记录（按最近安装时间倒序，同时间按 id 倒序） */
    List<MarketInstall> installsOfList(String uid) {
        return installMapper.selectList(new QueryWrapper<MarketInstall>()
                .eq("uid", uid).orderByDesc("update_time").orderByDesc("id"));
    }

    Map<String, MarketInstall> installsOf(String uid, Set<String> itemIds) {
        if (itemIds.isEmpty()){ return Map.of(); }
        Map<String, MarketInstall> out = new LinkedHashMap<>();
        for (MarketInstall r : installMapper.selectList(new QueryWrapper<MarketInstall>()
                .eq("uid", uid).in("item_id", itemIds))) {
            out.put(r.getItemId(), r);
        }
        return out;
    }
}
