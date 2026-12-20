package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

/** 移动文档到知识库请求（kbId 空=移回个人默认库）。 */
@Data
@Schema(description = "移动文档到其他知识库请求")
public class KbMoveDocRequest {
    @Schema(description = "目标知识库 ID")
    private String kbId;
}
