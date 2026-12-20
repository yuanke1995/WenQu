package com.wenqu.ai.vo.skill;

import io.swagger.v3.oas.annotations.media.Schema;

/** 技能的一次使用记录。 */
@Schema(description = "技能的一次使用记录")
public record SkillRecentUseVo(
        @Schema(description = "使用该技能的会话 ID") String sessionId,
        @Schema(description = "使用时刻（统计存储原值）") Object at,
        @Schema(description = "会话标题（会话已删除为空串）") String title) {
}
