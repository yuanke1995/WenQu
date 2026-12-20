package com.wenqu.ai.vo.memory;

import io.swagger.v3.oas.annotations.media.Schema;

/** 记忆文件正文。 */
@Schema(description = "记忆文件正文")
public record MemoryFileVo(
        @Schema(description = "相对路径") String path,
        @Schema(description = "文件正文") String content,
        @Schema(description = "字符数") int size) {
}
