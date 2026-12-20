package com.wenqu.ai.vo.tenant;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/** 租户落点清单中的库表行数项。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "租户落点清单中的库表行数项")
public record TenantInventoryTableVo(
        @Schema(description = "表名")
        String table,
        @Schema(description = "该租户在本表的行数（查询失败时不返回）")
        Long rows,
        @Schema(description = "查询失败原因（成功时不返回）")
        String error) {
}
