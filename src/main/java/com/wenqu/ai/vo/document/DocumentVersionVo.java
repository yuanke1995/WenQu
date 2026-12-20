package com.wenqu.ai.vo.document;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/** 文档版本行。 */
@Schema(description = "文档历史版本行")
public record DocumentVersionVo(
        @Schema(description = "版本号（越大越新）") Integer version,
        @Schema(description = "该版本的块数") Integer chunkCount,
        @Schema(description = "该版本的创建时刻") LocalDateTime createTime) {
}
