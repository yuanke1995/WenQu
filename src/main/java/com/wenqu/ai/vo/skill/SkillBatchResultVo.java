package com.wenqu.ai.vo.skill;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** 技能批量操作汇总。 */
@Schema(description = "技能批量操作汇总")
public record SkillBatchResultVo(
        @Schema(description = "逐条结果") List<SkillBatchItemVo> results,
        @Schema(description = "成功条数") int ok,
        @Schema(description = "失败条数") int failed) {
}
