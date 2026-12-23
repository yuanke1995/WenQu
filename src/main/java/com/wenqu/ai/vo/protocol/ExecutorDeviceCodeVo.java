package com.wenqu.ai.vo.protocol;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 执行器换设备令牌响应：未授权时不含 token/executorId/uid。 */
public record ExecutorDeviceCodeVo(
        String status,
        String name,
        @JsonInclude(JsonInclude.Include.NON_NULL) String token,
        @JsonInclude(JsonInclude.Include.NON_NULL) String executorId,
        @JsonInclude(JsonInclude.Include.NON_NULL) String uid) {
}
