package com.wenqu.ai.vo.tenant;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/** 工作区标识可用性查询结果。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TenantAvailabilityVo(boolean available, String reason, List<String> suggestions) {
}
