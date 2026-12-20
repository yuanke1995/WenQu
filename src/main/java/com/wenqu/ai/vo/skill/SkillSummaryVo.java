package com.wenqu.ai.vo.skill;

import io.swagger.v3.oas.annotations.media.Schema;

/** 技能页头统计条。 */
@Schema(description = "技能页头统计条")
public record SkillSummaryVo(
        @Schema(description = "技能总数") int total,
        @Schema(description = "生效中（未停用）的数量") int active,
        @Schema(description = "近 30 天总读取次数") int reads30dTotal,
        @Schema(description = "生效中且 30 天零调用的数量") int zeroCall,
        @Schema(description = "缺描述的数量") int missingDesc) {
}
