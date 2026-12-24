package com.wenqu.ai.vo.project;

import java.util.List;
import java.util.Map;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 会话工作区文件清单（本机目录或云端沙盒）。
 * <p>{@code local} 只在本机目录口径出现，{@code localOffline} 只在「钉了本机但执行器离线」时出现，
 * 故这两个键按非空下发；条目行的 {@code viewUrl/preview/ext} 按类型增减，保持动态行。
 */
@Schema(description = "会话工作区文件清单")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record WorkspaceSessionFilesVo(
        @Schema(description = "文件条目（按修改时间倒序）") List<Map<String, Object>> files,
        @Schema(description = "文件总数") int total,
        @Schema(description = "是否因文件过多被截断") boolean truncated,
        @Schema(description = "是否来自本机目录（仅本机口径返回）") Boolean local,
        @Schema(description = "钉住的本机目录执行器离线、当前展示的是云端沙盒那份（仅该情形返回）")
        Boolean localOffline) {
}
