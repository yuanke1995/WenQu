package com.wenqu.ai.vo.ops;

import io.swagger.v3.oas.annotations.media.Schema;

/** 系统巡检单项结果。 */
@Schema(description = "系统巡检单项结果")
public record OpsCheckupCheckVo(
        @Schema(description = "巡检项标识（前端分组与定位用）")
        String key,
        @Schema(description = "所属分组：平台依赖 / 安全与审计 / 问答链路")
        String group,
        @Schema(description = "巡检项名称（给管理员看的中文名）")
        String name,
        @Schema(description = "结论：ok=正常 warn=要留意 fail=必须处理")
        String level,
        @Schema(description = "当前实测值或现象描述")
        String detail,
        @Schema(description = "本项耗时（毫秒）")
        long ms,
        @Schema(description = "处置建议（不是工程师日志）")
        String hint) {
}
