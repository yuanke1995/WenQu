package com.wenqu.ai.vo.org;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/** 认证源连接测试结果。 */
@Schema(description = "认证源连接测试结果")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record IdentityTestVo(
        @Schema(description = "连接是否可用") boolean ok,
        @Schema(description = "失败原因（成功时不返回）") String error) {
}
