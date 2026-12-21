package com.wenqu.ai.service.market;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.MarketItemMapper;
import com.wenqu.ai.mapper.MarketVersionMapper;
import com.wenqu.ai.model.MarketItem;
import com.wenqu.ai.vo.market.MarketItemVo;
import com.wenqu.ai.service.market.MarketPublishPayloadBuilder.PublishPayload;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import com.wenqu.ai.service.ops.AuditService;

/**
 * 市场上架与元信息管理：普通类型上架、编辑展示信息、上下架。
 * 从 {@link MarketService} 拆出；事务边界仍由门面方法持有。
 */
class MarketPublishService {

    private static final int MAX_SUMMARY = 256;
    private static final int MAX_RELEASE_NOTE = 4000;

    private final MarketItemMapper itemMapper;
    private final MarketPayloadStore payloadStore;
    private final AuditService audit;
    private final MarketAccessGuard guard;
    private final MarketViewAssembler viewAssembler;
    private final MarketVersionRecorder versionRecorder;
    private final MarketPublishPayloadBuilder payloadBuilder;
    /** 只包住多表写：payload 打包与快照文件写在事务外，避免把 zip I/O 一起挂进事务。 */
    private final TransactionTemplate tx;

    MarketPublishService(MarketItemMapper itemMapper, MarketPayloadStore payloadStore, AuditService audit,
                         PlatformTransactionManager txManager, MarketAccessGuard guard,
                         MarketViewAssembler viewAssembler, MarketVersionMapper versionMapper,
                         MarketPublishPayloadBuilder payloadBuilder) {
        this.itemMapper = itemMapper;
        this.payloadStore = payloadStore;
        this.audit = audit;
        this.guard = guard;
        this.viewAssembler = viewAssembler;
        this.versionRecorder = new MarketVersionRecorder(versionMapper);
        this.payloadBuilder = payloadBuilder;
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * 上架（三类型）：skill=自己安装的技能（ref=技能名）；agent=自己可管理的智能体（ref=agentId）；
     * workflow=自己可管理的工作流（ref=workflowId）。
     * <p>同一作者同 item_type + item_key 重复上架 = 更新同一条（快照覆盖、重新上架）。
     * 更新要求内容指纹真的变化，并且必须填写「这次改了什么」——装过的人会看到这段说明；
     * 只改卡片文案请走 {@link #updateMeta}，不会产生新版本。</p>
     */
    MarketItemVo publish(MarketService.PublishReq req) {
        String uid = req.uid();
        String type = req.type();
        String ref = req.ref();
        String summary = req.summary();
        String description = req.description();
        String tags = req.tags();
        String version = req.version();
        String releaseNote = req.releaseNote();
        String t = MarketCodecs.normalizeType(type);
        PublishPayload pl = payloadBuilder.build(uid, type, t, ref);
        String finalSummary = MarketCodecs.clean(summary == null || summary.isBlank()
                ? pl.defaultSummary() : summary.trim(), MAX_SUMMARY, "简介");
        String finalVersion = payloadBuilder.resolveVersion(uid, t, ref, version);
        String finalTags = MarketCodecs.normalizeTags(tags);

        MarketItem existing = itemMapper.selectOne(new QueryWrapper<MarketItem>()
                .eq("item_type", t)
                .eq("item_key", pl.itemKey())
                .eq("author_uid", uid));
        boolean update = existing != null;
        String previousHash = update ? MarketCodecs.normalizeHash(existing.getContentHash()) : null;
        MarketItem item = update ? existing : newItem(uid, t, pl.itemKey());
        item.setName(pl.name());
        item.setSummary(finalSummary);
        // 重新上架时前端可能没带回详细介绍（详情拉取失败/未改动）：保留库里原文，避免一次发布把介绍清空
        if (description != null){ item.setDescription(description.trim()); }
        else if (!update){ item.setDescription(""); }
        item.setTags(finalTags);
        item.setVersion(finalVersion);
        item.setStatus(MarketItem.STATUS_ONLINE);
        // 快照先落位再写库：库里路径永远指向存在的文件；写库失败留下的孤儿文件会被下次同 id 上架覆盖
        String rel = t + "/" + item.getId() + pl.payloadExt();
        payloadStore.writePayloadBytes(pl.payload(), rel);
        item.setPayloadPath(rel);
        // 内容指纹：徽标只认内容变化，不认版本号（版本号纯展示）。
        // 技能 zip 对同一份技能字节确定（文件按名排序、条目时间取 mtime），内容没变指纹就不变
        String hash = MarketCodecs.sha256Of(pl.payload());
        item.setContentHash(hash);
        String note = releaseNote == null ? "" : releaseNote.trim();
        validateReleaseNote(note, update, previousHash, hash);
        final MarketItem target = item;
        final String targetKey = pl.itemKey();
        final boolean isUpdate = update;
        final String release = note;
        MarketItem saved = tx.execute(status -> {
            saveItem(target, isUpdate);
            versionRecorder.recordVersion(target, isUpdate ? release : (release.isEmpty() ? "首次上架" : release));
            audit.record("[AUDIT] 市场上架 uid={} item={} type={} key={} version={} update={}",
                    uid, target.getId(), t, targetKey, finalVersion, isUpdate);
            return target;
        });
        return viewAssembler.view(saved, null, Map.of(), uid);
    }

    private static MarketItem newItem(String uid, String t, String itemKey) {
        MarketItem item = new MarketItem();
        item.setId(UUID.randomUUID().toString().replace("-", ""));
        item.setItemType(t);
        item.setItemKey(itemKey);
        item.setAuthorUid(uid);
        item.setInstallCount(0);
        return item;
    }

    private void saveItem(MarketItem target, boolean isUpdate) {
        if (isUpdate) {
            itemMapper.updateById(target);
        } else {
            itemMapper.insert(target);
        }
    }

    /** 供门面转发的版本历史写入（同一份裁剪口径） */
    void recordVersion(MarketItem item, String note) {
        versionRecorder.recordVersion(item, note);
    }

    private void validateReleaseNote(String note, boolean update, String previousHash, String hash) {
        if (note.length() > MAX_RELEASE_NOTE) {
            throw new BizException("发布说明过长（最多 " + MAX_RELEASE_NOTE + " 字）");
        }
        if (!update){ return; }
        // 内容没变 = 这次上架不会产生任何新东西：拦下来并指路「编辑信息」，避免版本历史被空更新刷屏
        if (Objects.equals(previousHash, hash)) {
            throw new BizException("内容没有变化，未生成新版本；只改简介或标签请用「编辑信息」");
        }
        if (note.isEmpty()) {
            throw new BizException("请填写这次改了什么，装过的人会看到这段说明");
        }
    }

    /** 编辑展示信息：只动卡片文案，不动快照、版本与指纹，因此不会产生新版本、不会触发「有更新」。 */
    MarketItemVo updateMeta(String uid, String id, String summary, String description, String tags) {
        MarketItem item = guard.requireManageable(uid, id);
        String s = MarketCodecs.clean(summary, MAX_SUMMARY, "简介");
        itemMapper.update(null, new UpdateWrapper<MarketItem>()
                .eq("id", item.getId())
                .set("summary", s)
                .set("description", description == null ? "" : description.trim())
                .set("tags", MarketCodecs.normalizeTags(tags)));
        audit.record("[AUDIT] 市场编辑信息 uid={} item={}", uid, id);
        MarketItem fresh = itemMapper.selectById(id);
        return viewAssembler.view(fresh, guard.installsOf(uid, Set.of(id)).get(id),
                viewAssembler.authorNames(Set.of(fresh.getAuthorUid())), uid);
    }

    /** 上架人/管理员：上下架。下架后列表不可见、安装被拒；已装副本不受影响。 */
    MarketItemVo setStatus(String uid, String id, boolean online) {
        MarketItem item = guard.requireManageable(uid, id);
        itemMapper.update(null, new UpdateWrapper<MarketItem>()
                .eq("id", id).set("status", online ? MarketItem.STATUS_ONLINE : MarketItem.STATUS_OFFLINE));
        audit.record("[AUDIT] 市场{} uid={} item={}", online ? "上架" : "下架", uid, id);
        return viewAssembler.view(itemMapper.selectById(id), null, Map.of(), uid);
    }
}
