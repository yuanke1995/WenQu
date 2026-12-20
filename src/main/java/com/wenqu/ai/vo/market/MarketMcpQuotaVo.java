package com.wenqu.ai.vo.market;

import io.swagger.v3.oas.annotations.media.Schema;

/** MCP 服务配额（「已达上限（N/10）」文案与四态判定的同源数据）。 */
@Schema(description = "MCP 服务配额")
public record MarketMcpQuotaVo(
        @Schema(description = "已登记的服务数") int used,
        @Schema(description = "每人上限") int max) {
}
