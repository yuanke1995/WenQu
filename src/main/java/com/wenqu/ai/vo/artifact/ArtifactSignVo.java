package com.wenqu.ai.vo.artifact;

import io.swagger.v3.oas.annotations.media.Schema;

/** 刷新后的签名下载地址。 */
@Schema(description = "刷新后的签名下载地址")
public record ArtifactSignVo(
        @Schema(description = "产物 ID") String id,
        @Schema(description = "落盘文件名") String filename,
        @Schema(description = "新的签名下载地址") String url) {
}
