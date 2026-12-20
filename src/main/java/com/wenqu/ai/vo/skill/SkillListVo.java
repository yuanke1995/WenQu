package com.wenqu.ai.vo.skill;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.Map;

/** 技能管理清单（行 + 配额 + 页头统计）。 */
@Schema(description = "技能管理清单")
public record SkillListVo(
        @Schema(description = "技能行") List<SkillRowVo> skills,
        @Schema(description = "个人技能配额（键名由技能存储决定，原样透出）") Map<String, Object> limits,
        @Schema(description = "页头统计") SkillSummaryVo summary) {
}
