package com.wenqu.ai.vo.provider;

import io.swagger.v3.oas.annotations.media.Schema;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * 引用批量替换结果。
 * <p>失败分支（目标不可用）只有 {@code error} 一个键；成功分支带 replaced/failed/remaining。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "引用批量替换结果（失败分支只有 error 一个键）")
public record ProviderReplaceResultVo(
        @Schema(description = "整体失败原因（目标不存在/与来源相同；成功时为 null）")
        String error,
        @Schema(description = "成功替换的逐条明细")
        List<ProviderReplaceItemVo> replaced,
        @Schema(description = "失败条目")
        List<ProviderReplaceItemVo> failed,
        @Schema(description = "替换后仍引用本供应商的位置数")
        Integer remaining) {

    /** 失败分支：目标不存在 / 与来源相同。 */
    public static ProviderReplaceResultVo error(String message) {
        return new ProviderReplaceResultVo(message, null, null, null);
    }
}
