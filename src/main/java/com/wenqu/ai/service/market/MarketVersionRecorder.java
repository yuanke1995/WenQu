package com.wenqu.ai.service.market;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.wenqu.ai.mapper.MarketVersionMapper;
import com.wenqu.ai.model.MarketItem;
import com.wenqu.ai.model.MarketVersion;
import lombok.RequiredArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * 市场版本历史写入与裁剪（保留最近 20 条），从 {@link MarketService} 拆出。
 */
@RequiredArgsConstructor
class MarketVersionRecorder {

    private static final int VERSION_KEEP = 20;
    /** 版本发布序号：毫秒时间戳 + 进程内自增，保证同一秒多次发布也能稳定排序 */
    private static final AtomicLong VERSION_SEQ = new AtomicLong();

    private final MarketVersionMapper versionMapper;

    /** 写一条版本历史并裁剪到最近 20 条（版本号只展示，匹配与排序用时间）。 */
    void recordVersion(MarketItem item, String note) {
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

    void deleteByItem(String itemId) {
        versionMapper.delete(new QueryWrapper<MarketVersion>().eq("item_id", itemId));
    }
}
