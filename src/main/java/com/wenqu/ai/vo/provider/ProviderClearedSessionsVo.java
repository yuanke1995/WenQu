package com.wenqu.ai.vo.provider;

import io.swagger.v3.oas.annotations.media.Schema;

/** 清除指向该供应商的会话模型选择结果。 */
@Schema(description = "清除指向该供应商的会话模型选择结果")
public record ProviderClearedSessionsVo(
        @Schema(description = "被清除模型选择的会话条数")
        int cleared) {
}
