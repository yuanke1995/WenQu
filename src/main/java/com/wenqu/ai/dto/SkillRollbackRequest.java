package com.wenqu.ai.dto;

import lombok.Data;

/** 回滚技能版本请求体：ts 兼容数字或数字字符串。 */
@Data
public class SkillRollbackRequest {

    private Object ts;
}
