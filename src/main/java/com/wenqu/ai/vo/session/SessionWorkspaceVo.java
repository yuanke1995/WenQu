package com.wenqu.ai.vo.session;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 当前会话所属工作区摘要（聊天页头部标识用）。 */
@Schema(description = "会话所属工作区摘要（聊天页头部标识与档位选择器数据源）")
public record SessionWorkspaceVo(
        @Schema(description = "工作区 ID（空=没挂工作区）") String projectId,
        @Schema(description = "工作区显示名（未命名或隐式容器显示「会话」）") String name,
        @Schema(description = "是否为隐式兜底容器（非用户显式创建）") boolean implicit,
        @Schema(description = "工作区是否已归档（归档后不可运行）") boolean archived,
        @Schema(description = "是否为本机目录工作区") boolean isLocal,
        @Schema(description = "是否为 SSH 别名工作区") boolean isSshAlias,
        @Schema(description = "SSH 别名（非 SSH 工作区为空串）") String sshAlias,
        @Schema(description = "绑定的执行器 ID（空=未绑定）") String executorId,
        @Schema(description = "绑定的执行器当前是否在线") boolean executorOnline,
        @Schema(description = "授权根目录清单（聊天页悬浮提示与「本机文件」入口用）") List<SessionWorkspaceRootVo> roots,
        @Schema(description = "会话级工作区后端：local=本机执行器目录 cloud=云端沙盒 空=未指定") String wsBackend,
        @Schema(description = "会话级工作区根路径（空=未指定）") String wsRoot,
        @Schema(description = "会话级执行器 ID（空=未指定）") String wsExecutorId,
        @Schema(description = "会话级执行器当前是否在线") boolean wsExecutorOnline,
        @Schema(description = "会话是否钉住在本机执行器") boolean sessionLocal,
        @Schema(description = "本轮实际生效的后端：local/cloud/空（钉住本机但执行器离线时回落 cloud）") String wsEffective,
        @Schema(description = "会话级权限档位：research/standard/autonomous（空=跟随智能体）") String permissionPreset) {
}
