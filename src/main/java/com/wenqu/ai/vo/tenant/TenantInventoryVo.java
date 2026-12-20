package com.wenqu.ai.vo.tenant;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/** 租户落点清单（备份与恢复用）。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TenantInventoryVo(
        String tenantId,
        List<TenantInventoryMemberVo> members,
        List<TenantInventoryDirVo> files,
        long filesBytes,
        long filesMissing,
        List<TenantInventoryTableVo> tables,
        long rows,
        List<String> redisKeyPatterns,
        Integer kbCount,
        String redisKeyPatternsError,
        List<String> notInTenantScope) {
}
