package com.wenqu.ai.vo.identity;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * 侧栏菜单树节点（按角色授权 + 个人偏好裁剪后的结果）。
 * <p>{@code parentId}/{@code icon} 为空时仍然带键（改造前如此），只有 {@code children} 在没有子菜单时不出现。
 */
@Schema(description = "侧栏菜单树节点")
public record MenuNodeVo(
        @Schema(description = "菜单 ID") String id,
        @Schema(description = "父菜单 ID（顶级为 null）") String parentId,
        @Schema(description = "菜单名") String name,
        @Schema(description = "图标名（antdv 组件名；未设置为 null）") String icon,
        @Schema(description = "前端路由路径") String path,
        @Schema(description = "排序值（升序）") Integer sortOrder,
        @Schema(description = "是否显示：1=显示 0=隐藏") Integer visible,
        @Schema(description = "渲染形态：sidebar=侧栏项 / tab=页内页签 / group=分组容器") String renderAs,
        @Schema(description = "是否内置菜单：1=内置 0=自定义") Integer builtin,
        @Schema(description = "子菜单（无子菜单时不返回该键）")
        @JsonInclude(JsonInclude.Include.NON_NULL) List<MenuNodeVo> children) {
}
