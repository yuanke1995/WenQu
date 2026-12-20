package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

import java.util.List;

/** 智能体批量删除请求。 */
@Data
@Schema(description = "批量删除智能体请求")
public class AgentBatchDeleteRequest {
    @Schema(description = "要删除的智能体 ID 清单")
    private List<String> ids;
}
