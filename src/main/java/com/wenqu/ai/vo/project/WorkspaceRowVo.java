package com.wenqu.ai.vo.project;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** 工作区行（列表与详情共用）。 */
@Schema(description = "工作区行")
public record WorkspaceRowVo(
        @Schema(description = "工作区 ID") String id,
        @Schema(description = "工作区名称（conversation 工作区为 null）") String name,
        @Schema(description = "分类：conversation=快速对话工作区 / project=用户创建") String purpose,
        @Schema(description = "状态：active=使用中 / archived=已归档") String status,
        @Schema(description = "展示名（conversation 工作区显示「会话」）") String displayName,
        @Schema(description = "记忆是否隔离：1=是 0=否") Integer memoryIsolated,
        @Schema(description = "是否是 conversation 工作区（快速对话）") boolean isConversation,
        @Schema(description = "是否是本机目录工作区") boolean isLocal,
        @Schema(description = "是否是 SSH 别名工作区") boolean isSshAlias,
        @Schema(description = "SSH 别名（非 SSH 工作区为空串）") String sshAlias,
        @Schema(description = "后端类型：local=本机 / ssh=远程 SSH") String backendType,
        @Schema(description = "绑定的本机执行器设备 ID（未绑定为空串）") String executorId,
        @Schema(description = "后端路由用的执行器 ID（SSH 工作区为空串）") String executorVirtualId,
        @Schema(description = "执行器是否在线") boolean executorOnline,
        @Schema(description = "授权根目录") List<WorkspaceRootVo> roots,
        @Schema(description = "图标（未设置为空串）") String icon,
        @Schema(description = "标识色（未设置为空串）") String color,
        @Schema(description = "创建时刻（ISO 字符串）") String createTime) {
}
