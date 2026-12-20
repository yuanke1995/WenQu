package com.wenqu.ai.vo.ops;

/** 系统巡检单项结果。 */
public record OpsCheckupCheckVo(
        String key,
        String group,
        String name,
        String level,
        String detail,
        long ms,
        String hint) {
}
