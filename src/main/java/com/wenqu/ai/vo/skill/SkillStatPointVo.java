package com.wenqu.ai.vo.skill;

import io.swagger.v3.oas.annotations.media.Schema;

/** 技能读取趋势的一天。 */
@Schema(description = "技能读取趋势的一天")
public record SkillStatPointVo(
        @Schema(description = "日期（yyyy-MM-dd）") String date,
        @Schema(description = "当天读取次数") int count) {
}
