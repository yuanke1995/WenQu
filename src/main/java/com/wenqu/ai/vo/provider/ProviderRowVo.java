package com.wenqu.ai.vo.provider;

import java.time.LocalDateTime;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 供应商列表行（管理界面）。
 * <p>凭据永不出服务端：{@code apiKey} 不在本视图里，只有 {@code apiKeyMasked}；
 * 额度与核验状态由列表页直接展示，不另开接口。
 */
@Schema(description = "供应商列表行（管理界面）")
public record ProviderRowVo(
        @Schema(description = "供应商 ID")
        String id,
        @Schema(description = "供应商名称")
        String name,
        @Schema(description = "图标（内置图标 key 或图片 URL；空=字母头像）")
        String icon,
        @Schema(description = "网关地址")
        String baseUrl,
        @Schema(description = "脱敏后的 API Key（****+后 4 位；凭据本体永不出服务端）")
        String apiKeyMasked,
        @Schema(description = "聊天补全路径覆盖（空=默认 /v1/chat/completions）")
        String completionsPath,
        @Schema(description = "向量路径覆盖（空=默认 /v1/embeddings）")
        String embeddingsPath,
        @Schema(description = "协议类型（当前恒为 openai）")
        String apiType,
        @Schema(description = "是否启用")
        boolean enabled,
        @Schema(description = "备注")
        String remark,
        @Schema(description = "排序值（小在前）")
        Integer sortOrder,
        @Schema(description = "归属用户 uid（谁建归谁）")
        String ownerUid,
        @Schema(description = "当前请求者是否可管理")
        boolean manageable,
        @Schema(description = "额度状态：exhausted=额度不足 null=正常")
        String quotaStatus,
        @Schema(description = "是否额度不足（与 quotaStatus 同源，供前端直接判断）")
        boolean quotaBlocked,
        @Schema(description = "额度不足原因")
        String quotaMessage,
        @Schema(description = "额度状态判定时刻（正常为 null）")
        LocalDateTime quotaCheckedAt,
        @Schema(description = "最近一次主动核验时刻（null=从未核验）")
        LocalDateTime lastVerifiedAt,
        @Schema(description = "核验往返耗时（毫秒）")
        Integer lastVerifyMs,
        @Schema(description = "核验结果：ok/unreachable/rejected/expired（null=从未核验）")
        String verifyStatus,
        @Schema(description = "核验失败原因摘要（ok 时为 null）")
        String verifyMessage,
        @Schema(description = "已启用模型的速览（最多 12 条，超出折叠为「+N」）")
        java.util.List<ProviderModelBriefVo> modelBriefs,
        @Schema(description = "登记的模型总数")
        int modelCount,
        @Schema(description = "各模型类型的数量（类型码 → 条数）")
        java.util.Map<String, Integer> typeCounts,
        @Schema(description = "近 7 天调用量")
        ProviderUsageVo usage7d,
        @Schema(description = "仍引用本供应商的位置数（仅停用的行计算，启用中恒为 0）")
        int refCount) {

    /** 填充用量与停用引用数（列表查询后由调用方补齐，其余字段不变）。 */
    public ProviderRowVo withUsageAndRef(long calls, int refCount) {
        return new ProviderRowVo(id, name, icon, baseUrl, apiKeyMasked, completionsPath, embeddingsPath,
                apiType, enabled, remark, sortOrder, ownerUid, manageable, quotaStatus, quotaBlocked,
                quotaMessage, quotaCheckedAt, lastVerifiedAt, lastVerifyMs, verifyStatus, verifyMessage,
                modelBriefs, modelCount, typeCounts, new ProviderUsageVo(calls), refCount);
    }
}
