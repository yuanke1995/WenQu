package com.wenqu.ai.vo.protocol;

/** 执行器授权码待确认信息。 */
public record ExecutorDeviceInfoVo(
        String userCode,
        String name,
        String os,
        long expiresAt,
        String status) {
}
