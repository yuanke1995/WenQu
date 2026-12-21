package com.wenqu.ai.service.market;

import com.wenqu.ai.mapper.MarketItemMapper;
import com.wenqu.ai.model.MarketItem;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;

/**
 * 官方条目（{@code author_uid=system}）种入市场：工作流模板与内置技能。
 * <p>语义（启动期幂等）：不存在则建（默认上架中）；已存在时内容指纹不变不动库
 * （避免 updateTime 跳动改列表排序），指纹变化才刷新元数据并记版本。
 * 管理员下架过的不会被重新上架（status 与安装计数不动）；payload 文件始终重写一份（容错孤儿删除）。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MarketOfficialSeeder {

    private static final int MAX_SUMMARY = 256;

    private final MarketItemMapper itemMapper;
    private final MarketPayloadStore payloadStore;
    private final MarketService marketService;

    /** 官方工作流模板种入市场：DSL 变化时刷新内容与指纹。 */
    public void seedOfficialWorkflow(String key, String name, String description, String dsl) {
        byte[] bytes = payloadStore.workflowPayloadJson(name, description, dsl).getBytes(StandardCharsets.UTF_8);
        upsertOfficial(new OfficialItem(MarketItem.TYPE_WORKFLOW, key, name, description, description, "", "1",
                bytes, "平台模板"));
    }

    /** 官方内置技能种入市场的入参包。 */
    public record SkillSeed(String key, String name, String summary, String description, String version,
                            byte[] zipBytes) {
    }

    /**
     * 官方内置技能种入市场：classpath 里的内置技能不再常驻个人技能目录，
     * 而是以 {@code item_type=skill、author_uid=system} 的官方条目供用户按需安装。
     */
    public void seedOfficialSkill(SkillSeed seed) {
        upsertOfficial(new OfficialItem(MarketItem.TYPE_SKILL, seed.key(), seed.name(), seed.summary(),
                seed.description(), "官方",
                seed.version() == null || seed.version().isBlank() ? "1" : seed.version(),
                seed.zipBytes(), "平台内置技能"));
    }

    private record OfficialItem(String type, String key, String name, String summary, String description,
                                String tags, String version, byte[] bytes, String note) {
    }

    /** 按（类型、key、system 作者）幂等建或刷新；内容指纹变化才更新元数据并记版本。 */
    private void upsertOfficial(OfficialItem in) {
        String type = in.type();
        String key = in.key();
        String name = in.name();
        String summary = in.summary();
        String description = in.description();
        String tags = in.tags();
        String version = in.version();
        byte[] bytes = in.bytes();
        String note = in.note();
        MarketItem item = itemMapper.selectOne(new QueryWrapper<MarketItem>()
                .eq("item_type", type)
                .eq("item_key", key)
                .eq("author_uid", MarketItem.AUTHOR_SYSTEM));
        String hash = MarketCodecs.sha256Of(bytes);
        String ext = MarketItem.TYPE_SKILL.equals(type) ? ".zip" : ".json";
        String cleanSummary = MarketCodecs.clean(summary, MAX_SUMMARY, "简介");
        if (item == null) {
            item = new MarketItem();
            item.setId(UUID.randomUUID().toString().replace("-", ""));
            item.setItemType(type);
            item.setItemKey(key);
            item.setAuthorUid(MarketItem.AUTHOR_SYSTEM);
            item.setInstallCount(0);
            item.setName(name);
            item.setSummary(cleanSummary);
            item.setDescription(description);
            item.setTags(tags);
            item.setVersion(version);
            item.setStatus(MarketItem.STATUS_ONLINE);
            item.setPayloadPath(type + "/" + item.getId() + ext);
            payloadStore.writePayloadBytes(bytes, item.getPayloadPath());
            item.setContentHash(hash);
            itemMapper.insert(item);
            marketService.recordVersion(item, note);
            log.info("[MARKET] 官方条目已种入市场：{}（{}）", name, type);
            return;
        }
        payloadStore.writePayloadBytes(bytes, item.getPayloadPath());
        if (!Objects.equals(MarketCodecs.normalizeHash(item.getContentHash()), hash)) {
            item.setName(name);
            item.setSummary(cleanSummary);
            item.setDescription(description);
            item.setTags(tags);
            item.setVersion(version);
            item.setContentHash(hash);
            itemMapper.updateById(item);
            marketService.recordVersion(item, note + "更新");
            log.info("[MARKET] 官方条目内容已刷新：{}（{}）", name, type);
        }
    }
}
