package com.wenqu.ai.service.market;

import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.MarketItemMapper;
import com.wenqu.ai.mapper.MarketVersionMapper;
import com.wenqu.ai.model.MarketItem;
import com.wenqu.ai.util.McpServerRules;
import com.wenqu.ai.vo.market.MarketItemVo;


import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import com.wenqu.ai.service.ops.AuditService;

/**
 * MCP 目录条目管理：管理员登记/更新平台官方 MCP 目录项（不含凭据）。
 * 从 {@link MarketService} 拆出；事务边界由门面 {@code publishMcp} 持有。
 */
class MarketMcpCatalogService {

    private static final int MAX_SUMMARY = 256;

    private final MarketItemMapper itemMapper;
    private final MarketPayloadStore payloadStore;
    private final AuditService audit;
    private final MarketAccessGuard guard;
    private final MarketViewAssembler viewAssembler;
    private final MarketVersionRecorder versionRecorder;
    private final MarketPublishPayloadBuilder payloadBuilder;

    MarketMcpCatalogService(MarketItemMapper itemMapper, MarketPayloadStore payloadStore, AuditService audit,
                            MarketAccessGuard guard, MarketViewAssembler viewAssembler,
                            MarketVersionMapper versionMapper, MarketPublishPayloadBuilder payloadBuilder) {
        this.itemMapper = itemMapper;
        this.payloadStore = payloadStore;
        this.audit = audit;
        this.guard = guard;
        this.viewAssembler = viewAssembler;
        this.versionRecorder = new MarketVersionRecorder(versionMapper);
        this.payloadBuilder = payloadBuilder;
    }

    /**
     * MCP 目录条目上架（<b>仅管理员</b>）：没有 ref 概念，管理员直接登记服务地址——
     * 不允许普通用户上架（目录面向全员展示，会变成内网地址外泄与 SSRF 放大面）。
     * <p>payload 只存 {@code {name, url, type, requiresAuth}}，<b>永不收凭据</b>（headers 由安装人
     * 在 MCP 页自行补充）；条目统一 {@code author_uid=system}（平台官方），重复保存同名 = 更新同一条。
     */
    MarketItemVo publishMcp(String uid, Map<String, Object> body) {
        if (!guard.isAdmin()){ throw new BizException(403, "MCP 目录仅平台管理员可维护"); }
        String name = MarketCodecs.str(body, "name");
        String url = MarketCodecs.str(body, "url");
        String mcpType = McpServerRules.normalizeType(MarketCodecs.str(body, "mcpType"));
        McpServerRules.validate(name, url);
        boolean requiresAuth = Boolean.TRUE.equals(body.get("requiresAuth"))
                || "true".equalsIgnoreCase(String.valueOf(body.get("requiresAuth")));
        String summary = MarketCodecs.clean(MarketCodecs.str(body, "summary"), MAX_SUMMARY, "简介");
        String finalTags = MarketCodecs.normalizeTags(MarketCodecs.str(body, "tags"));
        String version = payloadBuilder.resolveVersion(uid, MarketItem.TYPE_MCP, name,
                MarketCodecs.str(body, "version"));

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
        payloadStore.writePayloadBytes(payloadBytes, rel);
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
            versionRecorder.recordVersion(item, update ? "目录信息更新" : "首次登记");
        }
        audit.record("[AUDIT] 市场 MCP 目录{} uid={} item={} key={} url={} update={}",
                update ? "更新" : "上架", uid, item.getId(), name, url, update);
        return viewAssembler.view(itemMapper.selectById(item.getId()), null, Map.of(), uid);
    }
}
