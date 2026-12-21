package com.wenqu.ai.vo.provider;

import io.swagger.v3.oas.annotations.media.Schema;

/** 引用批量替换的逐条结果（成功带新引用，失败带原因）。 */
@Schema(description = "引用批量替换的逐条结果")
public record ProviderReplaceItemVo(
        @Schema(description = "引用类型码")
        String kind,
        @Schema(description = "引用位置名称")
        String name,
        @Schema(description = "替换后的模型引用（成功时）")
        String newRef,
        @Schema(description = "失败原因（成功时为 null）")
        String error) {
}
