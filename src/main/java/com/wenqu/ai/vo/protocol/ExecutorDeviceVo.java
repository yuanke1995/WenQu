package com.wenqu.ai.vo.protocol;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;

/** 执行器设备清单行（在线态由服务端补在末列）。 */
@Schema(description = "执行器设备清单行（在线态由服务端补在末列）。")
public record ExecutorDeviceVo(
        @Schema(description = "标识")
        Object id,
        @Schema(description = "名称")
        Object name,
        @Schema(description = "操作系统")
        Object os,
        @JsonProperty("last_seen")
        @Schema(description = "最近在线时间")
        Object lastSeen,
        @Schema(description = "是否已撤销")
        Object revoked,
        @Schema(description = "是否在线")
        boolean online
) {
}
