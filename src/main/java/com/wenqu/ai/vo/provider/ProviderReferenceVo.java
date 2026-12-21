package com.wenqu.ai.vo.provider;

import io.swagger.v3.oas.annotations.media.Schema;

/** 引用位置（知识库/文档/定时任务/工作流/个人默认/游客分享/会话覆盖）。 */
@Schema(description = "供应商被引用的单个位置")
public record ProviderReferenceVo(
        @Schema(description = "引用类型码：kbEmbedding/kbGraph/rerank/docVision/scheduledJob/workflow/userDefault/session 等")
        String kind,
        @Schema(description = "引用类型中文名（如「知识库向量模型」）")
        String label,
        @Schema(description = "引用位置的可读名称（如知识库名、工作流名）")
        String name,
        @Schema(description = "引用位置 ID（前端跳转参数）")
        String id,
        @Schema(description = "后果与处置建议")
        String hint,
        @Schema(description = "是否可就地修改（false=需用户本人处理，如会话覆盖）")
        boolean editable) {
}
