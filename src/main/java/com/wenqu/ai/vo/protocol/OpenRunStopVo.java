package com.wenqu.ai.vo.protocol;

/** 停止运行结果（status 是停请求后的即时状态）。 */
public record OpenRunStopVo(String runId, boolean stopped, String status) {
}
