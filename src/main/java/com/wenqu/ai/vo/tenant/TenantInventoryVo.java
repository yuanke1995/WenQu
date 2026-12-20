package com.wenqu.ai.vo.tenant;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 租户落点清单（备份与恢复用）。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "租户落点清单（备份与按租户恢复用）")
public record TenantInventoryVo(
        @Schema(description = "租户标识")
        String tenantId,
        @Schema(description = "成员清单")
        List<TenantInventoryMemberVo> members,
        @Schema(description = "盘上目录清单（每成员数处）")
        List<TenantInventoryDirVo> files,
        @Schema(description = "全部目录占用字节数合计")
        long filesBytes,
        @Schema(description = "不存在的目录个数")
        long filesMissing,
        @Schema(description = "按租户归属的表与行数（仅列行数 >0 的表）")
        List<TenantInventoryTableVo> tables,
        @Schema(description = "库内行数合计")
        long rows,
        @Schema(description = "Redis 键形态（向量索引与限流键）")
        List<String> redisKeyPatterns,
        @Schema(description = "该租户知识库数（键枚举失败时不返回）")
        Integer kbCount,
        @Schema(description = "Redis 键枚举失败原因（成功时不返回）")
        String redisKeyPatternsError,
        @Schema(description = "不随租户走的全局部分说明")
        List<String> notInTenantScope) {
}
