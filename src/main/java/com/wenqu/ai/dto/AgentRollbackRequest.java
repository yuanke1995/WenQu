package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

/** 智能体配置回滚请求。 */
@Data
@Schema(description = "智能体配置回滚请求")
public class AgentRollbackRequest {
    @Schema(description = "要回滚到的历史版本号")
    private Object version;
}
