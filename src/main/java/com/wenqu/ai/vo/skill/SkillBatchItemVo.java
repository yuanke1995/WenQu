package com.wenqu.ai.vo.skill;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/** 技能批量操作的单条结果。 */
@Schema(description = "技能批量操作单条结果")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SkillBatchItemVo(
        @Schema(description = "技能名") String name,
        @Schema(description = "本条是否成功") boolean ok,
        @Schema(description = "失败原因（成功时不返回）") String msg) {
}
