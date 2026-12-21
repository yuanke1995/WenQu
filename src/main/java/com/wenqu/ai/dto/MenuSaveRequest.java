package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 菜单新建/编辑请求。 */
@Data
@Schema(description = "菜单新增/更新请求")
public class MenuSaveRequest {
    @Schema(description = "上级菜单 ID（空=顶级）")
    private Object parentId;
    @Schema(description = "菜单名称")
    private Object name;
    @Schema(description = "图标 key")
    private Object icon;
    @Schema(description = "路由路径")
    private Object path;
    @Schema(description = "排序值（小在前）")
    private Object sortOrder;
    @Schema(description = "是否显示：1=显示 0=隐藏")
    private Object visible;
    @Schema(description = "渲染形态（如 tab）")
    private Object renderAs;
}
