package com.wenqu.ai.vo.protocol;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** 执行器目录浏览结果。 */
@Schema(description = "执行器目录浏览结果。")
public record ExecutorBrowseVo(
        @Schema(description = "路径")
        Object path,
        @Schema(description = "目录列表")
        List<ExecutorDirVo> dirs
) {
}
