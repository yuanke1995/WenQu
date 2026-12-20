package com.wenqu.ai.vo.tenant;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 工作区标识可用性查询结果。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "工作区标识可用性查询结果")
public record TenantAvailabilityVo(
        @Schema(description = "该标识是否可用")
        boolean available,
        @Schema(description = "可用或不可用的原因（一句给用户看的话）")
        String reason,
        @Schema(description = "不可用时的候选标识建议（仅「已被占用」时返回）")
        List<String> suggestions) {
}
