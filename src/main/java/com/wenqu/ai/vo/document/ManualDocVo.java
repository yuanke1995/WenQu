package com.wenqu.ai.vo.document;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/** 官方手册篇目。 */
@Schema(description = "官方手册篇目（随版本分发，同步后入库）")
public record ManualDocVo(
        @Schema(description = "篇目 ID；src: 前缀表示尚未入库的随包源文件") String id,
        @Schema(description = "源文件名") String fileName,
        @Schema(description = "展示标题（去扩展名与序号前缀）") String title,
        @Schema(description = "入库状态：0=生效 2=解析中 3=解析失败") Integer status,
        @Schema(description = "已切分的块数") Integer chunkCount,
        @Schema(description = "解析失败原因（成功时为空）") String failReason,
        @Schema(description = "最近更新时间（未入库为空）") LocalDateTime updateTime) {
}
