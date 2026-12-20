package com.wenqu.ai.vo.org;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/** 部门行（实体全字段）。 */
@Schema(description = "部门行")
public record DepartmentVo(
        @Schema(description = "部门 ID") String id,
        @Schema(description = "部门名称") String name,
        @Schema(description = "部门说明") String description,
        @Schema(description = "上级部门 ID（顶级为 null）") String parentId,
        @Schema(description = "逻辑删除标记：0=未删除（正常行恒为 0）") Integer deleted,
        @Schema(description = "创建时刻") LocalDateTime createTime,
        @Schema(description = "更新时刻") LocalDateTime updateTime) {
}
