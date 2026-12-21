package com.wenqu.ai.service.market;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.MarketInstallLogMapper;
import com.wenqu.ai.mapper.MarketInstallMapper;
import com.wenqu.ai.mapper.MarketItemMapper;
import com.wenqu.ai.mapper.MarketVersionMapper;
import com.wenqu.ai.model.MarketInstall;
import com.wenqu.ai.model.MarketInstallLog;
import com.wenqu.ai.model.MarketItem;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import com.wenqu.ai.service.ops.AuditService;

/**
 * 市场条目删除：连快照、安装记录、版本历史与安装流水一并清理。
 * 从 {@link MarketService} 拆出；事务边界由门面 {@code delete} 持有。
 */
@Slf4j
class MarketRemovalService {

    private final MarketItemMapper itemMapper;
    private final MarketInstallMapper installMapper;
    private final MarketInstallLogMapper installLogMapper;
    private final MarketPayloadStore payloadStore;
    private final AuditService audit;
    private final MarketAccessGuard guard;
    private final MarketVersionRecorder versionRecorder;

    MarketRemovalService(MarketItemMapper itemMapper, MarketInstallMapper installMapper,
                         MarketInstallLogMapper installLogMapper, MarketPayloadStore payloadStore,
                         AuditService audit, MarketAccessGuard guard, MarketVersionMapper versionMapper) {
        this.itemMapper = itemMapper;
        this.installMapper = installMapper;
        this.installLogMapper = installLogMapper;
        this.payloadStore = payloadStore;
        this.audit = audit;
        this.guard = guard;
        this.versionRecorder = new MarketVersionRecorder(versionMapper);
    }

    /** 上架人/管理员：删除条目（连快照与安装记录；已装进别人目录的技能副本动不了，也不该动）。 */
    void delete(String uid, String id) {
        MarketItem item = guard.requireManageable(uid, id);
        if (MarketItem.AUTHOR_SYSTEM.equals(item.getAuthorUid())) {
            throw new BizException("官方条目不可删除；不需要时请下架（下架后不再展示，历史安装不受影响）");
        }
        itemMapper.deleteById(id);
        installMapper.delete(new QueryWrapper<MarketInstall>().eq("item_id", id));
        versionRecorder.deleteByItem(id);
        installLogMapper.delete(new QueryWrapper<MarketInstallLog>().eq("item_id", id));
        try {
            Files.deleteIfExists(payloadStore.payloadOf(item));
        } catch (IOException e) {
            log.warn("[MARKET] 快照删除失败 item={}: {}", id, e.toString());
        }
        audit.record("[AUDIT] 市场删除 uid={} item={}", uid, id);
    }
}
