package com.wenqu.ai.vo.kb;

import java.time.LocalDateTime;
import io.swagger.v3.oas.annotations.media.Schema;

/** 单库洞察的最近活动（文档或图谱构建）。 */
@Schema(description = "单库洞察的最近活动项")
public record KbRecentVo(
        @Schema(description = "类型：doc=文档 graph=图谱构建")
        String type,
        @Schema(description = "文档 ID（图谱行无此字段）")
        String docId,
        @Schema(description = "名称（文档名或构建进度文案）")
        String name,
        @Schema(description = "文档状态或图谱构建标记")
        Integer status,
        @Schema(description = "活动时刻")
        LocalDateTime time) {
}
