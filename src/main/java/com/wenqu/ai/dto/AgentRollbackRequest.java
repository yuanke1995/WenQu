package com.wenqu.ai.dto;

import lombok.Data;

/** 智能体配置回滚请求。 */
@Data
public class AgentRollbackRequest {
    private Object version;
}
