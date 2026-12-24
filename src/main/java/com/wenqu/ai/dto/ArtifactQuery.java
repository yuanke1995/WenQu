package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 产物列表查询参数（GET /artifact 的 query 参数对象：Spring 按名字绑定，HTTP 契约不变）。 */
@Data
@Schema(description = "产物列表查询参数")
public class ArtifactQuery {
    @Schema(description = "关键词")
    private String keyword;
    @Schema(description = "归属工作区 id")
    private String workspaceId;
    @Schema(description = "产物类型")
    private String kind;
    @Schema(description = "时间范围")
    private String timeRange;
    @Schema(description = "只看即将过期")
    private Boolean expiring;
    @Schema(description = "排序字段")
    private String sort;
}
