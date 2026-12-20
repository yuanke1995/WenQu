package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 新建/更新供应商请求（apiKey 留空或 **** 掩码=不改已存密钥）。 */
@Data
@Schema(description = "供应商新建/更新请求")
public class ProviderSaveRequest {
    @Schema(description = "供应商名称（必填）")
    private String name;
    @Schema(description = "图标：内置图标 key 或 http(s) 图片 URL（空=前端字母头像）")
    private String icon;
    @Schema(description = "网关地址（必填，需以 http:// 或 https:// 开头）")
    private String baseUrl;
    @Schema(description = "API Key 明文（保存时 RSA 加密入库；更新时留空或 **** 掩码=不修改已存密钥）")
    private String apiKey;
    @Schema(description = "聊天补全路径覆盖（留空用默认 /v1/chat/completions；需以 / 开头）")
    private String completionsPath;
    @Schema(description = "向量路径覆盖（留空用默认 /v1/embeddings；需以 / 开头）")
    private String embeddingsPath;
    @Schema(description = "协议类型（省略=openai）")
    private String apiType;
    @Schema(description = "是否启用（省略=启用）")
    private Boolean enabled;
    @Schema(description = "备注")
    private String remark;
    @Schema(description = "排序值（小在前；省略=0）")
    private Object sortOrder;
}
