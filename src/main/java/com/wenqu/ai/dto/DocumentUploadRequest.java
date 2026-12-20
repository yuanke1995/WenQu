package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** 上传/网页导入的公共可选参数（multipart 表单/查询参数在 Controller 显式绑定后装入）。 */
@Schema(description = "文档上传参数（multipart 表单与 URL 导入共用）")
public record DocumentUploadRequest(
        @Schema(description = "文档描述（≤500 字）") String description,
        @Schema(description = "目标知识库 ID（空=默认知识库）") String kbId,
        @Schema(description = "文档级视觉模型覆盖（空=跟随知识库）") String visionRef,
        @Schema(description = "同名新版本是否确认覆盖") boolean force) {
}
