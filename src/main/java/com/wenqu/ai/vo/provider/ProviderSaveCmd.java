package com.wenqu.ai.vo.provider;

import io.swagger.v3.oas.annotations.media.Schema;

/** 新建/更新供应商的参数包（归属、网关、路径、启停与排序等字段）。 */
@Schema(description = "新建或更新供应商的参数包（内部参数包）")
public record ProviderSaveCmd(
        @Schema(description = "供应商 ID（新建为空）") String id,
        @Schema(description = "供应商名称") String name,
        @Schema(description = "图标标识") String icon,
        @Schema(description = "接口基础地址 baseUrl") String baseUrl,
        @Schema(description = "API Key 明文；空或掩码 **** 时保留已存密钥") String rawApiKey,
        @Schema(description = "对话补全路径") String completionsPath,
        @Schema(description = "向量路径") String embeddingsPath,
        @Schema(description = "接口类型") String apiType,
        @Schema(description = "是否启用：0/1") Boolean enabled,
        @Schema(description = "备注") String remark,
        @Schema(description = "排序序号") Integer sortOrder,
        @Schema(description = "操作人 uid") String operator) {
}
