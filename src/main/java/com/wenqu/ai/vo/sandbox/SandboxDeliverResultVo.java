package com.wenqu.ai.vo.sandbox;

import io.swagger.v3.oas.annotations.media.Schema;

/** 沙盒文件取回为产物的结果（与产物写入同形）。 */
@Schema(description = "沙盒文件取回为产物的结果")
public record SandboxDeliverResultVo(
        @Schema(description = "产物 ID") String id,
        @Schema(description = "下载地址（已签名）") String url,
        @Schema(description = "落盘文件名") String filename,
        @Schema(description = "扩展名（不含点）") String ext,
        @Schema(description = "预览形态") String preview,
        @Schema(description = "字节数") Integer size,
        @Schema(description = "说明（未填写为空串）") String description) {
}
