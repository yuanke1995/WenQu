package com.wenqu.ai.vo.hitl;

import io.swagger.v3.oas.annotations.media.Schema;

/** 工具外溢原文的按字符分段读取结果。 */
@Schema(description = "工具外溢原文（按字符偏移分段读回）")
public record HitlToolOutputVo(
        @Schema(description = "外溢 ID") String id,
        @Schema(description = "产出该原文的工具名") String tool,
        @Schema(description = "工具当时产出的整份字数（留存可能更短）") int chars,
        @Schema(description = "盘上这份的字数") int size,
        @Schema(description = "本次读取的起始字符偏移") int from,
        @Schema(description = "本次读取的结束字符偏移（不含）") int to,
        @Schema(description = "本段正文") String content,
        @Schema(description = "后面是否还有未读内容") boolean more,
        @Schema(description = "下一段的起始偏移（没有更多为 -1）") int next,
        @Schema(description = "本次是否没读全（兼容旧字段名）") boolean truncated,
        @Schema(description = "是否属于带外输出（out-of-band）") boolean outOfBand) {
}
