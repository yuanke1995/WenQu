package com.wenqu.ai.dto;

import lombok.Data;

import java.util.List;

/** 智能体批量删除请求。 */
@Data
public class AgentBatchDeleteRequest {
    private List<String> ids;
}
