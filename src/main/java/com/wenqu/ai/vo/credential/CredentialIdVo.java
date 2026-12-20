package com.wenqu.ai.vo.credential;

import io.swagger.v3.oas.annotations.media.Schema;

/** 删除凭据的结果。 */
@Schema(description = "删除凭据的结果")
public record CredentialIdVo(
        @Schema(description = "被删除的凭据 ID") String id) {
}
