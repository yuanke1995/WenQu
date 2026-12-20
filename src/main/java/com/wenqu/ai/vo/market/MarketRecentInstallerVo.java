package com.wenqu.ai.vo.market;

import io.swagger.v3.oas.annotations.media.Schema;

/** 最近安装人。 */
@Schema(description = "最近安装人")
public record MarketRecentInstallerVo(
        @Schema(description = "安装人 uid") String uid,
        @Schema(description = "安装时刻（ISO 字符串）") String time,
        @Schema(description = "安装人显示名") String name) {
}
