package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 上传/网页导入的公共可选参数（multipart 表单按名字绑定：description/kbId/visionRef/force）。
 */
@Data
@Schema(description = "文档上传参数（multipart 表单与 URL 导入共用）")
public class DocumentUploadRequest {
    @Schema(description = "文档描述（≤500 字）")
    private String description;
    @Schema(description = "目标知识库 ID（空=默认知识库）")
    private String kbId;
    @Schema(description = "文档级视觉模型覆盖（空=跟随知识库）")
    private String visionRef;
    @Schema(description = "同名新版本是否确认覆盖")
    private boolean force = false;
}
