package com.wenqu.ai.vo.apikey;

import io.swagger.v3.oas.annotations.media.Schema;

/** 只回 id 的删除结果。 */
@Schema(description = "删除 API Key 的结果")
public record ApiKeyIdVo(
        @Schema(description = "被删除的 Key ID") String id) {
}
