package com.wenqu.ai.service.model;

import com.wenqu.ai.model.ModelInfo;
import com.wenqu.ai.model.Provider;
import com.wenqu.ai.vo.provider.ProviderGroupVo;
import com.wenqu.ai.vo.provider.ProviderModelBriefVo;
import com.wenqu.ai.vo.provider.ProviderModelOptionVo;
import com.wenqu.ai.vo.provider.ProviderRowVo;
import com.wenqu.ai.vo.provider.ProviderUsageVo;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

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

    /** 视觉模型名里的 vl 词元（前后非小写字母界定，如 qwen2-vl-72b / 4vl? 避免误伤普通词） */
    private static final Pattern VL_TOKEN = Pattern.compile(".*(^|[^a-z])vl([^a-z]|$).*");

    private ModelViews() {}

    /** 模型名是否带有视觉词元（vision/llava/internvl/qvq/vl）。 */
    static boolean isVisionName(String m) {
        return m.contains("vision") || m.contains("llava") || m.contains("internvl") || m.contains("qvq")
                || VL_TOKEN.matcher(m).find();
    }

    /** 供应商列表行（管理界面；每行带 manageable 与额度/核验状态）。 */
    static ProviderRowVo providerRow(Provider p, String role, ProviderViewDeps deps) {
        ModelSummary summary = modelSummary(p, deps);
        boolean quotaBlocked = ModelQuotaService.isBlocked(p);
        return new ProviderRowVo(
                p.getId(),
                p.getName(),
                p.getIcon(),
                p.getBaseUrl(),
                deps.mask(p.getApiKey()),
                p.getCompletionsPath(),
                p.getEmbeddingsPath(),
                p.getApiType(),
                !Integer.valueOf(0).equals(p.getEnabled()),
                p.getRemark(),
                p.getSortOrder(),
                p.getOwnerUid(),
                deps.canManage(p),
                // 额度状态：让供应商列表直接呈现「额度不足」标记与原因，不必另开接口
                quotaBlocked ? ModelQuotaService.QUOTA_EXHAUSTED : null,
                quotaBlocked,
                quotaBlocked ? p.getQuotaMessage() : null,
                quotaBlocked ? p.getQuotaCheckedAt() : null,
                // 主动核验结果（ProviderVerifyService 写回）：列表页状态点与「上次核验」的唯一数据源
                p.getLastVerifiedAt(),
                p.getLastVerifyMs(),
                p.getVerifyStatus(),
                p.getVerifyMessage(),
                summary.briefs(),
                summary.total(),
                summary.typeCounts(),
                new ProviderUsageVo(0),
                0);
    }

    /** 模型速览与类型计数（卡片不打开「管理模型」也看得见登记了什么）。 */
    private record ModelSummary(List<ProviderModelBriefVo> briefs, int total, Map<String, Integer> typeCounts) {
    }

    private static ModelSummary modelSummary(Provider p, ProviderViewDeps deps) {
        Map<String, Integer> typeCounts = new LinkedHashMap<>();
        for (String t : deps.types()){ typeCounts.put(t, 0); }
        int total = 0;
        // 上限 12 防单家几百模型撑爆列表载荷，超出部分前端折叠为「+N」进矩阵看全量
        List<ProviderModelBriefVo> briefs = new ArrayList<>();
        for (ModelInfo mi : deps.modelsOf(p.getId())) {
            total++;
            typeCounts.merge(mi.getModelType() == null ? deps.otherType() : mi.getModelType(), 1, Integer::sum);
            if (Integer.valueOf(0).equals(mi.getEnabled()) || briefs.size() >= 12){ continue; }
            briefs.add(new ProviderModelBriefVo(
                    mi.getModelId(),
                    mi.getDisplayName(),
                    mi.getModelType(),
                    mi.getContextWindow()));
        }
        return new ModelSummary(briefs, total, typeCounts);
    }

    /** 选择器用的模型行（ref = providerId/modelId，不暴露 baseUrl/apiKey）。 */
    static ProviderModelOptionVo modelRow(Provider p, ModelInfo mi, boolean quotaBlocked, ModelViewDeps deps) {
        // 额度不足标记（供应商级）：选择器据此把该供应商下所有模型标灰禁选并说明原因。
        // 整供应商而非单模型——余额/配额是网关账户级的事，一个模型欠费意味着同一 Key 下全部模型都调不通。
        return new ProviderModelOptionVo(
                p.getId() + "/" + mi.getModelId(),
                mi.getModelId(),
                mi.getDisplayName() == null || mi.getDisplayName().isBlank()
                        ? mi.getModelId() : mi.getDisplayName(),
                mi.getModelType(),
                deps.visionCapable(mi),
                deps.toolCapable(mi),
                deps.reasoningLevelsOf(mi),
                mi.getDefaultReasoningLevel(),
                deps.resolveThinking(mi),
                // 上下文窗口（null=未登记用全局默认）：聊天页模型悬浮面板只展示这个登记上限
                mi.getContextWindow(),
                quotaBlocked,
                quotaBlocked ? p.getQuotaMessage() : null);
    }

    /** 选择器的供应商分组头（供应商级额度标记供前端只读分组头，不必逐行判断）。 */
    static ProviderGroupVo providerGroup(Provider p, boolean quotaBlocked, List<ProviderModelOptionVo> models) {
        return new ProviderGroupVo(
                p.getId(),
                p.getName(),
                p.getIcon(),
                quotaBlocked,
                quotaBlocked ? p.getQuotaMessage() : null,
                models);
    }

    /**
     * 类型过滤是否放行：支持逗号分隔多类型；期望 vision 时具备图片理解能力的也算；
     * 期望 chat 时放行 omni（全模态本质是对话模型，与 WorkflowEngine 的 chat 闸门同口径）。
     */
    static boolean typeMatches(ModelInfo mi, String type, ModelViewDeps deps) {
        if (type == null || type.isBlank()){ return true; }
        java.util.Set<String> wanted = new java.util.HashSet<>();
        for (String t : type.split(",")) {
            String s = t.trim();
            if (!s.isEmpty()){ wanted.add(s); }
        }
        if (wanted.isEmpty()){ return true; }
        if (wanted.contains(mi.getModelType())){ return true; }
        if (wanted.contains(ModelRegistryService.TYPE_VISION) && deps.visionCapable(mi)){ return true; }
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
