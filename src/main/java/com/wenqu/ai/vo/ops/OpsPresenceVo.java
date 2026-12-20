package com.wenqu.ai.vo.ops;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Map;

/** 在线快照：窗口小时数、在线人数与指定成员的最近活跃时间（Redis 不可用时 count=null 并带 warning）。 */
public record OpsPresenceVo(
        long windowHours,
        Long count,
        Map<String, String> users,
        @JsonInclude(JsonInclude.Include.NON_NULL) String warning) {
}
