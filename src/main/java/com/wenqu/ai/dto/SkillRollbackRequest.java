package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

/** 回滚技能版本请求体：ts 兼容数字或数字字符串。 */
@Data
@Schema(description = "技能版本回滚请求")
public class SkillRollbackRequest {

    @Schema(description = "要回滚到的版本时间戳")
    private Object ts;
}
