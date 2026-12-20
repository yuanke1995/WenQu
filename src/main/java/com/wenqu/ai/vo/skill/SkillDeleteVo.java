package com.wenqu.ai.vo.skill;

import io.swagger.v3.oas.annotations.media.Schema;

/** 删除技能的结果。 */
@Schema(description = "删除技能的结果")
public record SkillDeleteVo(
        @Schema(description = "被删除的技能名") String name) {
}
