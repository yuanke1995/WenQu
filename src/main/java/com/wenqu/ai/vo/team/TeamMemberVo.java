package com.wenqu.ai.vo.team;

import io.swagger.v3.oas.annotations.media.Schema;

/** 团队成员（成员会话）。 */
@Schema(description = "团队中的一个成员（成员会话）")
public record TeamMemberVo(
        @Schema(description = "成员会话 ID（可作为 @ 提及对象与直播流订阅目标）") String sessionId,
        @Schema(description = "成员显示名") String name,
        @Schema(description = "上级成员会话 ID（根会话的成员为根会话 ID）") String parentId,
        @Schema(description = "团队根会话 ID") String rootId,
        @Schema(description = "成员状态（由框架给出）") String state,
        @Schema(description = "成员绑定的智能体 ID") String agentId,
        @Schema(description = "成员会话名") String memberName,
        @Schema(description = "成员绑定的智能体名") String agentName,
        @Schema(description = "成员角色（lead=主成员，其余为协作成员）") String role) {
}
