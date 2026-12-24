package com.wenqu.ai.vo.project;

import io.swagger.v3.oas.annotations.media.Schema;

/** 工作区事项行。 */
@Schema(description = "工作区事项行")
public record WorkspaceItemVo(
        @Schema(description = "事项 ID") String id,
        @Schema(description = "所属工作区 ID") String workspaceId,
        @Schema(description = "标题") String title,
        @Schema(description = "备注") String note,
        @Schema(description = "状态") String status,
        @Schema(description = "关联会话 ID（未关联为 null）") String sessionId,
        @Schema(description = "排序值") Integer sortNo,
        @Schema(description = "创建时刻（ISO 字符串）") String createTime,
        @Schema(description = "更新时刻（ISO 字符串）") String updateTime) {
}
