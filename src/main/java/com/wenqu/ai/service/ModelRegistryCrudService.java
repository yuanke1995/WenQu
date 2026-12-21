package com.wenqu.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.ModelInfoMapper;
import com.wenqu.ai.mapper.ProviderMapper;
import com.wenqu.ai.model.ModelInfo;
import com.wenqu.ai.model.Provider;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 供应商与模型登记的写路径：供应商增改删、启停、模型库全量同步。
 *
 * <p>从 {@link ModelRegistryService} 拆出；写后刷新/广播由门面统一触发。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
class ModelRegistryCrudService {

    private final ProviderMapper providerMapper;
    private final ModelInfoMapper modelMapper;
    private final ConfigCryptoService crypto;

    /**
     * 新建/更新供应商。rawApiKey 为空或 **** 掩码时保留库中已存密钥（编辑场景未重输 Key）。
     * <p>
     * 归属：谁建归谁——新建一律 ownerUid = 创建人（管理员建的也归管理员本人，不共享给他人）。
     * 编辑不改归属（谁登记的永远属于谁）。
     */
    Provider saveProvider(String id, String name, String icon, String baseUrl, String rawApiKey,
                          String completionsPath, String embeddingsPath, String apiType,
                          Boolean enabled, String remark, Integer sortOrder, String operator) {
        validateProviderName(name);
        String url = normalizeBaseUrl(baseUrl);
        validateProviderPaths(completionsPath, embeddingsPath);
        Provider p = findProvider(id);
        boolean isNew = p == null;
        if (isNew) {
            p = newProvider(operator);
        }
        p.setName(name.trim());
        p.setIcon(icon == null ? "" : icon.trim());
        p.setBaseUrl(url);
        // 空值/掩码 → 保留已存密钥（isNew 时空值存空，Ollama 等无 Key 网关）
        applyApiKey(p, rawApiKey);
        applyProviderEndpoints(p, completionsPath, embeddingsPath, apiType);
        applyProviderMeta(p, enabled, remark, sortOrder);
        saveProviderRow(p, isNew, operator);
        return p;
    }

    private static void validateProviderName(String name) {
        if (name == null || name.isBlank()){ throw new IllegalArgumentException("供应商名称不能为空"); }
    }

    private static String normalizeBaseUrl(String baseUrl) {
        String url = baseUrl == null ? "" : baseUrl.trim();
        while (url.endsWith("/")){ url = url.substring(0, url.length() - 1); }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw new IllegalArgumentException("网关地址需以 http:// 或 https:// 开头");
        }
        return url;
    }

    private static void validateProviderPaths(String completionsPath, String embeddingsPath) {
        for (String p : new String[]{completionsPath, embeddingsPath}) {
            if (p != null && !p.isBlank() && !p.trim().startsWith("/")) {
                throw new IllegalArgumentException("路径需以 / 开头（留空用默认值）");
            }
        }
    }

    private Provider findProvider(String id) {
        if (id == null || id.isBlank()){ return null; }
        return providerMapper.selectById(id);
    }

    private static Provider newProvider(String operator) {
        Provider p = new Provider();
        p.setId(UUID.randomUUID().toString());
        p.setCreatedBy(operator);
        // 谁建归谁（管理员建的也归本人，不再有平台共享）
        p.setOwnerUid(operator);
        return p;
    }

    private void applyApiKey(Provider p, String rawApiKey) {
        if (rawApiKey != null && !rawApiKey.isBlank() && !rawApiKey.startsWith("****")) {
            p.setApiKey(crypto.encrypt(rawApiKey.trim()));
        } else if (p.getApiKey() == null) {
            p.setApiKey("");
        }
    }

    private static void applyProviderEndpoints(Provider p, String completionsPath, String embeddingsPath,
                                               String apiType) {
        p.setCompletionsPath(completionsPath == null ? "" : completionsPath.trim());
        p.setEmbeddingsPath(embeddingsPath == null ? "" : embeddingsPath.trim());
        p.setApiType(apiType == null || apiType.isBlank() ? "openai" : apiType.trim());
    }

    private static void applyProviderMeta(Provider p, Boolean enabled, String remark, Integer sortOrder) {
        p.setEnabled(enabled == null || enabled ? 1 : 0);
        p.setRemark(remark == null ? "" : remark.trim());
        p.setSortOrder(sortOrder == null ? 0 : sortOrder);
    }

    private void saveProviderRow(Provider p, boolean isNew, String operator) {
        if (isNew) {
            providerMapper.insert(p);
            log.info("[Provider] 供应商已创建: {}（{}）by {}，归属={}", p.getName(), p.getBaseUrl(), operator, p.getOwnerUid());
        } else {
            providerMapper.updateById(p);
            log.info("[Provider] 供应商已更新: {}（{}）by {}", p.getName(), p.getBaseUrl(), operator);
        }
    }

    /**
     * 删除供应商（连同其模型登记）。被引用时拒绝；退役与个人专属（personalOnly）配置键的
     * 遗留行只告警不阻挡——前者界面无处可改，后者的引用归各用户个人设置管理，挡在这里只会
     * 形成删不掉又说不清的僵局。
     * <p>
     * 引用集合来自 {@link ModelReferenceScanner}（与「额度不足」「停用后引导」给用户看的
     * 「谁在用我」完全同一份口径）。
     */
    void deleteProvider(String id, ModelReferenceScanner referenceScanner) {
        Provider p = providerMapper.selectById(id);
        if (p == null){ throw new IllegalArgumentException("供应商不存在"); }
        List<ModelReferenceScanner.Reference> refs = referenceScanner.referencesOf(id);
        List<String> labels = new ArrayList<>();
        Map<String, Long> counted = new LinkedHashMap<>();
        for (ModelReferenceScanner.Reference r : refs) {
            // 不可就地修改的引用（如会话覆盖）不作为删除的阻挡项：它无处可改，
            // 挡在这里只会让用户无论如何都删不掉
            if (r.editable()){ counted.merge(r.label(), 1L, Long::sum); }
        }
        for (Map.Entry<String, Long> e : counted.entrySet()) {
            labels.add(e.getKey() + " ×" + e.getValue());
        }
        if (!labels.isEmpty()) {
            throw new IllegalArgumentException("供应商「" + p.getName() + "」仍被引用（" + String.join("、", labels)
                    + "），请先在知识库/系统设置/个人设置/定时任务/工作流里改用其他模型"
                    + "（点供应商卡片上的「查看引用」可逐处跳转）");
        }
        modelMapper.delete(new LambdaQueryWrapper<ModelInfo>().eq(ModelInfo::getProviderId, id));
        providerMapper.deleteById(id);
        log.info("[Provider] 供应商已删除: {}（{}）", p.getName(), p.getBaseUrl());
    }

    /** 更新供应商启停状态（列表开关） */
    void setProviderEnabled(String id, boolean enabled) {
        Provider p = providerMapper.selectById(id);
        if (p == null){ throw new IllegalArgumentException("供应商不存在"); }
        p.setEnabled(enabled ? 1 : 0);
        providerMapper.updateById(p);
    }

    /**
     * 批量保存供应商模型（全量同步语义）：入库/更新 incoming，删除该供应商下不在 incoming 中的登记。
     * modelId 重复时保留首条。先删后插必须整体事务化：中途失败回滚，不留下半同步的模型清单。
     */
    void saveModels(String providerId, List<Map<String, Object>> incoming, ModelEntryMapper.Deps deps) {
        Provider p = providerMapper.selectById(providerId);
        if (p == null){ throw new IllegalArgumentException("供应商不存在"); }
        List<ModelInfo> desired = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Map<String, Object> item : incoming == null ? List.<Map<String, Object>>of() : incoming) {
            String modelId = str(item.get("modelId"));
            if (modelId == null || modelId.isBlank() || !seen.add(modelId)){ continue; }
            desired.add(ModelEntryMapper.of(providerId, item, deps));
        }
        // 全量同步：模型登记是纯配置数据且量小，顺序写即可；整体包在事务里，中途失败全量回滚
        for (ModelInfo mi : modelMapper.selectList(new LambdaQueryWrapper<ModelInfo>()
            .eq(ModelInfo::getProviderId, providerId))) {
            boolean keep = desired.stream().anyMatch(d -> d.getModelId().equals(mi.getModelId()));
            if (!keep){ modelMapper.deleteById(mi.getId()); }
        }
        for (ModelInfo d : desired) {
            ModelInfo exist = modelMapper.selectOne(new LambdaQueryWrapper<ModelInfo>()
                    .eq(ModelInfo::getProviderId, providerId).eq(ModelInfo::getModelId, d.getModelId()));
            if (exist != null) {
                d.setId(exist.getId());
                modelMapper.updateById(d);
            } else {
                d.setId(UUID.randomUUID().toString());
                modelMapper.insert(d);
            }
        }
        log.info("[Provider] 供应商 {} 模型库已保存: {} 个", p.getName(), desired.size());
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
