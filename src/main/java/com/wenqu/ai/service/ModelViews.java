package com.wenqu.ai.service;

import com.wenqu.ai.model.ModelInfo;
import com.wenqu.ai.model.Provider;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 供应商/模型的前端行视图（从 {@link ModelRegistryService} 抽出的纯拼装）。
 *
 * <p>三条口径在这一族里反复出现，必须一致：
 * <ul>
 *   <li><b>凭据永不出服务端</b>：apiKey 一律脱敏为 {@code ****后4位}；</li>
 *   <li><b>额度标记是供应商级</b>：同一 Key 下所有模型同时不可用，逐模型算会漏；</li>
 *   <li><b>类型过滤带放宽</b>：期望 vision 时具备图片理解能力的也算（可与聊天并存）；
 *       期望 chat 时放行 omni（本质是对话模型）。</li>
 * </ul>
 *
 * <p>拆出来的理由：这些是「界面看什么」的映射，与注册表快照/Redis 同步/路由解析无关；
 * 混在一起时，改一个字段要读完整套缓存机制。
 */
final class ModelViews {

    private ModelViews() {}

    /** 供应商列表行（管理界面；每行带 manageable 与额度/核验状态）。 */
    static Map<String, Object> providerRow(Provider p, String role, ProviderViewDeps deps) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", p.getId());
        m.put("name", p.getName());
        m.put("icon", p.getIcon());
        m.put("baseUrl", p.getBaseUrl());
        m.put("apiKeyMasked", deps.mask(p.getApiKey()));
        m.put("completionsPath", p.getCompletionsPath());
        m.put("embeddingsPath", p.getEmbeddingsPath());
        m.put("apiType", p.getApiType());
        m.put("enabled", !Integer.valueOf(0).equals(p.getEnabled()));
        m.put("remark", p.getRemark());
        m.put("sortOrder", p.getSortOrder());
        m.put("ownerUid", p.getOwnerUid());
        m.put("manageable", deps.canManage(p));
        // 额度状态：让供应商列表直接呈现「额度不足」标记与原因，不必另开接口
        m.putAll(ModelQuotaService.quotaFields(p));
        // 主动核验结果（ProviderVerifyService 写回）：列表页状态点与「上次核验」的唯一数据源。
        // 与 quotaBlocked 一起决定健康档位——被动撞错的结论不因一次可达核验被抹掉
        m.put("lastVerifiedAt", p.getLastVerifiedAt());
        m.put("lastVerifyMs", p.getLastVerifyMs());
        m.put("verifyStatus", p.getVerifyStatus());
        m.put("verifyMessage", p.getVerifyMessage());
        putModelSummary(m, p, deps);
        return m;
    }

    /** 模型速览 chips 与类型计数（卡片不打开「管理模型」也看得见登记了什么）。 */
    private static void putModelSummary(Map<String, Object> m, Provider p, ProviderViewDeps deps) {
        Map<String, Integer> typeCounts = new LinkedHashMap<>();
        for (String t : deps.types()) typeCounts.put(t, 0);
        int total = 0;
        // 上限 12 防单家几百模型撑爆列表载荷，超出部分前端折叠为「+N」进矩阵看全量
        List<Map<String, Object>> briefs = new ArrayList<>();
        for (ModelInfo mi : deps.modelsOf(p.getId())) {
            total++;
            typeCounts.merge(mi.getModelType() == null ? deps.otherType() : mi.getModelType(), 1, Integer::sum);
            if (Integer.valueOf(0).equals(mi.getEnabled()) || briefs.size() >= 12) continue;
            Map<String, Object> b = new LinkedHashMap<>();
            b.put("modelId", mi.getModelId());
            b.put("displayName", mi.getDisplayName());
            b.put("modelType", mi.getModelType());
            b.put("inputPrice", mi.getInputPrice());
            b.put("outputPrice", mi.getOutputPrice());
            b.put("contextWindow", mi.getContextWindow());
            briefs.add(b);
        }
        m.put("modelBriefs", briefs);
        m.put("modelCount", total);
        m.put("typeCounts", typeCounts);
    }

    /** 选择器用的模型行（ref = providerId/modelId，不暴露 baseUrl/apiKey）。 */
    static Map<String, Object> modelRow(Provider p, ModelInfo mi, boolean quotaBlocked, ModelViewDeps deps) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ref", p.getId() + "/" + mi.getModelId());
        m.put("modelId", mi.getModelId());
        m.put("displayName", mi.getDisplayName() == null || mi.getDisplayName().isBlank()
                ? mi.getModelId() : mi.getDisplayName());
        m.put("type", mi.getModelType());
        m.put("visionCapable", deps.visionCapable(mi));
        m.put("toolCapable", deps.toolCapable(mi));
        m.put("reasoningLevels", deps.reasoningLevelsOf(mi));
        m.put("defaultReasoningLevel", mi.getDefaultReasoningLevel());
        m.put("thinking", deps.resolveThinking(mi));
        // 上下文窗口（null=未登记用全局默认）：聊天页模型悬浮面板只展示这个登记上限
        m.put("contextWindow", mi.getContextWindow());
        // 额度不足标记（供应商级）：选择器据此把该供应商下所有模型标灰禁选并说明原因。
        // 整供应商而非单模型——余额/配额是网关账户级的事，一个模型欠费意味着同一 Key
        // 下全部模型都调不通；个别模型单独不可用（如套餐不含某模型）由网关文案区分，
        // 但同样表现为额度类失败，标在供应商级才不会漏。
        m.put("quotaBlocked", quotaBlocked);
        m.put("quotaMessage", quotaBlocked ? p.getQuotaMessage() : null);
        return m;
    }

    /**
     * 类型过滤是否放行：支持逗号分隔多类型；期望 vision 时具备图片理解能力的也算；
     * 期望 chat 时放行 omni（全模态本质是对话模型，与 WorkflowEngine 的 chat 闸门同口径）。
     */
    static boolean typeMatches(ModelInfo mi, String type, ModelViewDeps deps) {
        if (type == null || type.isBlank()) return true;
        java.util.Set<String> wanted = new java.util.HashSet<>();
        for (String t : type.split(",")) {
            String s = t.trim();
            if (!s.isEmpty()) wanted.add(s);
        }
        if (wanted.isEmpty()) return true;
        if (wanted.contains(mi.getModelType())) return true;
        if (wanted.contains(ModelRegistryService.TYPE_VISION) && deps.visionCapable(mi)) return true;
        return wanted.contains(ModelRegistryService.TYPE_CHAT)
                && ModelRegistryService.TYPE_OMNI.equals(mi.getModelType());
    }

    /** 供应商排序口径：sortOrder 升序，再按名称（空名当空串）。 */
    static Comparator<Provider> providerOrder() {
        return Comparator.comparingInt((Provider p) -> p.getSortOrder() == null ? 0 : p.getSortOrder())
                .thenComparing(p -> p.getName() == null ? "" : p.getName());
    }

    /** 供应商行拼装依赖（脱敏、管理权、模型读取、类型表）。 */
    interface ProviderViewDeps {
        String mask(String apiKey);

        boolean canManage(Provider p);

        List<ModelInfo> modelsOf(String providerId);

        List<String> types();

        String otherType();
    }

    /** 模型行拼装依赖（能力判定与思考档解析）。 */
    interface ModelViewDeps {
        boolean visionCapable(ModelInfo mi);

        boolean toolCapable(ModelInfo mi);

        List<String> reasoningLevelsOf(ModelInfo mi);

        String resolveThinking(ModelInfo mi);
    }
}
