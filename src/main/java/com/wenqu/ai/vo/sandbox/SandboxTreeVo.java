package com.wenqu.ai.vo.sandbox;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * 沙盒目录清单。
 * <p>{@code path/entries} 只在可用时出现（不可用时只回 {@code available=false}），故按非空下发。
 */
@Schema(description = "沙盒目录清单")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SandboxTreeVo(
        @Schema(description = "是否可用") boolean available,
        @Schema(description = "本次列出的目录（可用时返回）") String path,
        @Schema(description = "目录条目（可用时返回）") List<SandboxEntryVo> entries) {
}
