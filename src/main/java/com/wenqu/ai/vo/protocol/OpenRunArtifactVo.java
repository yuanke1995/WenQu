package com.wenqu.ai.vo.protocol;

import io.swagger.v3.oas.annotations.media.Schema;

/** 开放运行产物条目。 */
@Schema(description = "开放运行产物条目。")
public record OpenRunArtifactVo(
        @Schema(description = "标识")
        String id,
        @Schema(description = "名称")
        String name,
        @Schema(description = "文件名")
        String filename,
        @Schema(description = "审批卡类型")
        String kind,
        @Schema(description = "预览类型")
        String preview,
        @Schema(description = "扩展名")
        String ext,
        @Schema(description = "大小（字节）")
        Integer size,
        @Schema(description = "创建时间")
        String createdAt,
        @Schema(description = "下载地址")
        String downloadUrl,
        @Schema(description = "签名有效期（秒）")
        int expiresInSeconds
) {
}
