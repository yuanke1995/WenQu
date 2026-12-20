package com.wenqu.ai.vo.tenant;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 租户落点清单中的库表行数项。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TenantInventoryTableVo(String table, Long rows, String error) {
}
