package com.wenqu.ai.vo.notify;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 测试推送的结果（逐设备）。 */
@Schema(description = "测试推送结果（逐设备）")
public record WebPushTestVo(
        @Schema(description = "逐设备结果") List<WebPushTestResultVo> results) {
}
