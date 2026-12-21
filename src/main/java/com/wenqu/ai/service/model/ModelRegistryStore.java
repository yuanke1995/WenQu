package com.wenqu.ai.service.model;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.ModelInfoMapper;
import com.wenqu.ai.mapper.ProviderMapper;
import com.wenqu.ai.model.ModelInfo;
import com.wenqu.ai.model.Provider;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 供应商与模型库的内存快照存储：一次构建、单次 volatile 发布，读方拿到同版本数据。
 *
 * <p>从 {@link ModelRegistryService} 拆出，缓存与索引访问统一收口。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
class ModelRegistryStore {

    private final ProviderMapper providerMapper;
    private final ModelInfoMapper modelMapper;

    private volatile Snapshot snap = Snapshot.of(List.of(), List.of());

    /**
     * 注册中心内存快照：列表与查询索引一次构建、单次 volatile 发布——读方拿到的是同版本数据，
     * 不会出现「列表已换、索引未换」的撕裂读。索引让路由解析与能力判定都走 O(1) 查询，
     * 不必每次线性扫全平台登记。
     */
    private record Snapshot(List<Provider> providers,
                            List<ModelInfo> models,
                            Map<String, Provider> providerIndex,
                            Map<String, ModelInfo> modelIndex,
                            Map<String, List<ModelInfo>> modelsByProvider) {

        static Snapshot of(List<Provider> ps, List<ModelInfo> ms) {
            Map<String, Provider> byId = new HashMap<>(Math.max(16, ps.size() * 2));
            for (Provider p : ps){ byId.put(p.getId(), p); }
            Map<String, ModelInfo> byRef = new HashMap<>(Math.max(16, ms.size() * 2));
            Map<String, List<ModelInfo>> byProvider = new HashMap<>();
            for (ModelInfo m : ms) {
                byRef.put(m.getProviderId() + "/" + m.getModelId(), m);
                byProvider.computeIfAbsent(m.getProviderId(), k -> new ArrayList<>()).add(m);
            }
            return new Snapshot(List.copyOf(ps), List.copyOf(ms), byId, byRef, byProvider);
        }

        /** 某供应商下的模型登记（保持读入时的相对顺序；无登记返回空列表） */
        List<ModelInfo> modelsOf(String providerId) {
            return modelsByProvider.getOrDefault(providerId, List.of());
        }
    }

    /** 全量重读供应商与模型库并重建索引（本地变更 / Redis 订阅通知时调用） */
    void reload() {
        try {
            List<Provider> ps = providerMapper.selectList(new LambdaQueryWrapper<Provider>());
            List<ModelInfo> ms = modelMapper.selectList(new LambdaQueryWrapper<ModelInfo>());
            snap = Snapshot.of(ps, ms);
        } catch (Exception e) {
            log.warn("[Provider] 供应商缓存重载失败: {}", e.getMessage());
        }
    }

    /** 直接读库里的供应商行（不走快照）。 */
    Provider providerRow(String id) {
        return providerMapper.selectById(id);
    }

    Provider providerById(String id) {
        if (id == null || id.isBlank()){ return null; }
        return snap.providerIndex().get(id);
    }

    List<Provider> providers() {
        return snap.providers();
    }

    List<ModelInfo> models() {
        return snap.models();
    }

    List<ModelInfo> modelsOf(String providerId) {
        return snap.modelsOf(providerId);
    }

    ModelInfo modelByRefKey(String key) {
        return snap.modelIndex().get(key);
    }

    ModelInfo modelByRef(String providerId, String modelId) {
        return snap.modelIndex().get(providerId + "/" + modelId);
    }
}
