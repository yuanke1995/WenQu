package com.wenqu.ai.vo.skill;

import io.swagger.v3.oas.annotations.media.Schema;

/** 技能启停结果。 */
@Schema(description = "技能启停结果")
public record SkillDisabledVo(
        @Schema(description = "技能名") String name,
        @Schema(description = "操作后的停用状态") boolean disabled) {
}
