package com.wenqu.ai.vo.ops;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 图片描述缓存统计。
 * <p>{@code newest/oldest} 为空时键不出现（原经 MyBatis 返回 Map，null 列不进 map）。
 */
@Schema(description = "图片描述缓存统计")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record DescCacheStatsVo(
        @Schema(description = "缓存条数") int total,
        @Schema(description = "涉及的视觉模型数") int models,
        @Schema(description = "最新一次命中时刻（无缓存时不返回该键）") Object newest,
        @Schema(description = "最旧一条的时刻（无缓存时不返回该键）") Object oldest) {
}
