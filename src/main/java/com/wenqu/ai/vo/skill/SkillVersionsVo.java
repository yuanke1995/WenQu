package com.wenqu.ai.vo.skill;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.Map;

/** 技能版本历史（结构由技能存储决定，原样透出）。 */
@Schema(description = "技能版本历史")
public record SkillVersionsVo(
        @Schema(description = "版本条目（每项含 ts 与摘要字段，结构由技能存储决定）") List<Map<String, Object>> versions) {
}
