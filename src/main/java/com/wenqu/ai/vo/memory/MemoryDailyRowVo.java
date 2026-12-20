package com.wenqu.ai.vo.memory;

import io.swagger.v3.oas.annotations.media.Schema;

/** 长期记忆日账文件行。 */
@Schema(description = "长期记忆日账文件行")
public record MemoryDailyRowVo(
        @Schema(description = "日期（yyyy-MM-dd）") String date,
        @Schema(description = "文件字节数（读取失败为 0）") Long size,
        @Schema(description = "最近修改时刻（ISO 字符串；读取失败为空串）") String updatedAt) {
}
