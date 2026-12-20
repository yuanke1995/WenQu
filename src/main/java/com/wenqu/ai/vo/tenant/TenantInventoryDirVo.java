package com.wenqu.ai.vo.tenant;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/** 租户落点清单中的磁盘目录项。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "租户落点清单中的磁盘目录项")
public record TenantInventoryDirVo(
        @Schema(description = "目录用途（记忆/沙盒工作区/产物/聊天附件/工具外溢原文/自装技能）")
        String kind,
        @Schema(description = "绝对路径")
        String path,
        @Schema(description = "该目录当前是否存在（不存在不代表异常，可能从未写过文件）")
        boolean exists,
        @Schema(description = "文件数（目录不存在时为 0）")
        long files,
        @Schema(description = "占用字节数")
        long bytes,
        @Schema(description = "该目录所属成员 uid")
        String uid,
        @Schema(description = "统计失败原因（成功时不返回）")
        String error) {
}
