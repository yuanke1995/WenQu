package com.wenqu.ai.vo.protocol;

import com.fasterxml.jackson.annotation.JsonProperty;

/** 执行器设备清单行（在线态由服务端补在末列）。 */
public record ExecutorDeviceVo(
        Object id,
        Object name,
        Object os,
        @JsonProperty("last_seen") Object lastSeen,
        Object revoked,
        boolean online) {
}
