package com.wenqu.ai.vo.chat;

import io.swagger.v3.oas.annotations.media.Schema;

/** 聊天附件上传结果。 */
@Schema(description = "聊天附件上传结果（当轮轻解析，不入库）")
public record ChatUploadedVo(
        @Schema(description = "附件文件 ID（随提问回传，用于本轮回读）") String fileId,
        @Schema(description = "原始文件名") String name,
        @Schema(description = "MIME 类型") String mime,
        @Schema(description = "字节数") long size) {
}
