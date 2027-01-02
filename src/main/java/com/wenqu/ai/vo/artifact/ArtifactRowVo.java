package com.wenqu.ai.vo.artifact;

import io.swagger.v3.oas.annotations.media.Schema;

/** 「我的产物」列表行。 */
@Schema(description = "产物列表行")
public record ArtifactRowVo(
        @Schema(description = "产物 ID（取内容/重命名/移动/删除都用它）") String id,
        @Schema(description = "落盘文件名") String filename,
        @Schema(description = "原始文件名（与 filename 同值，兼容旧字段名）") String originalFilename,
        @Schema(description = "展示名（重命名优先，否则文件名去扩展名）") String displayName,
        @Schema(description = "扩展名（不含点）") String ext,
        @Schema(description = "类型分组：page/doc/sheet/image/code/archive/other") String kind,
        @Schema(description = "预览形态：text/image/pdf/table/archive/none 等") String preview,
        @Schema(description = "字节数") Integer size,
        @Schema(description = "说明（未填写为空串）") String description,
        @Schema(description = "来源会话 ID（无来源为 null）") String sessionId,
        @Schema(description = "来源会话标题（会话已删除为 null）") String sessionTitle,
        @Schema(description = "来源会话是否还在") boolean sessionExists,
        @Schema(description = "所属工作区 ID（null=没挂工作区）") String workspaceId,
        @Schema(description = "创建时刻（ISO 字符串）") String createTime,
        @Schema(description = "预计清理时刻（ISO 字符串；保留天数 ≤0 表示永不清理，为 null）") String expireTime,
        @Schema(description = "下载地址（已签名）") String url,
        @Schema(description = "文件是否已不在磁盘（被清理/丢失）；true 时前端不再请求缩略与预览") boolean fileMissing) {
}
