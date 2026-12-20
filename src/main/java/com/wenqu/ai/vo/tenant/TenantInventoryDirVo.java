package com.wenqu.ai.vo.tenant;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 租户落点清单中的磁盘目录项。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TenantInventoryDirVo(
        String kind,
        String path,
        boolean exists,
        long files,
        long bytes,
        String uid,
        String error) {
}
