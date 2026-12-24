package com.wenqu.ai.vo.project;

import java.util.List;
import java.util.Map;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 工作区目录清单。
 * <p>条目行的 {@code viewUrl/preview/absPath/isRoot} 按文件类型与位置增减，故保持动态行。
 */
@Schema(description = "工作区目录清单")
public record WorkspaceFileListVo(
        @Schema(description = "回显的目录（虚拟路径；根层为空串）") String dir,
        @Schema(description = "条目（目录在前、文件按修改时间倒序）") List<Map<String, Object>> entries,
        @Schema(description = "本层条目总数") int total,
        @Schema(description = "是否因条目过多被截断") boolean truncated) {
}
