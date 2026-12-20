package com.wenqu.ai.vo.apikey;

import io.swagger.v3.oas.annotations.media.Schema;

/** 编辑 API Key 的结果。 */
@Schema(description = "编辑 API Key 的结果")
public record ApiKeyUpdateVo(
        @Schema(description = "Key ID") String id,
        @Schema(description = "新的用途名称") String name) {
}
