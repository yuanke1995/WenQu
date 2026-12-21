package com.wenqu.ai.service.market;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.wenqu.ai.mapper.MarketInstallLogMapper;
import com.wenqu.ai.mapper.MarketInstallMapper;
import com.wenqu.ai.mapper.MarketItemMapper;
import com.wenqu.ai.model.MarketInstall;
import com.wenqu.ai.model.MarketInstallLog;
import com.wenqu.ai.model.MarketItem;
import com.wenqu.ai.vo.market.MarketItemVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDateTime;
import java.util.Map;
import com.wenqu.ai.service.ops.AuditService;

/**
 * 安装收尾写入：安装记录、安装计数、安装流水与安装后视图。
 * 从 {@link MarketService} 拆出，保证所有物品类型共用同一份收尾口径。
 */
@Slf4j
@RequiredArgsConstructor
class MarketInstallRecorder {

    private final MarketInstallMapper installMapper;
    private final MarketItemMapper itemMapper;
    private final MarketInstallLogMapper installLogMapper;
    private final AuditService audit;
    private final MarketViewAssembler viewAssembler;

    /** 安装收尾：落安装记录（记当前指纹）+ 安装流水 + 计数 + 视图；失败路径不会走到这里（不留「装过」痕迹）。 */
    MarketItemVo finishInstall(String uid, MarketItem item, String action) {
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
        return viewAssembler.view(item, rec, Map.of(), uid);
    }
}
