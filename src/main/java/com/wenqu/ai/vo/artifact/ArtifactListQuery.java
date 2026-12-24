package com.wenqu.ai.vo.artifact;

import io.swagger.v3.oas.annotations.media.Schema;

/** 「我的产物」完整查询条件包：归属 + 关键词 + 工作区 + 类型 + 时间范围 + 即将清理 + 排序。 */
@Schema(description = "产物列表查询条件")
public record ArtifactListQuery(
        @Schema(description = "归属用户 uid") String uid,
        @Schema(description = "关键词（匹配文件名/显示名/说明）") String keyword,
        @Schema(description = "工作区 ID（null=不限；__unassigned__=未挂工作区）") String workspaceId,
        @Schema(description = "类型分组；空或 all=不限") String kind,
        @Schema(description = "时间范围 7d/30d/90d/mtd；空或 all=不限") String timeRange,
        @Schema(description = "只看 7 天内将被清理的产物") Boolean expiring,
        @Schema(description = "排序：time_desc/time_asc/size_desc/size_asc/name_asc") String sort) {
}
