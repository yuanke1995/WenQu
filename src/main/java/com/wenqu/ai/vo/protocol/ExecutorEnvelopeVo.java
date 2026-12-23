package com.wenqu.ai.vo.protocol;

import io.swagger.v3.oas.annotations.media.Schema;

/** 执行器自助接口统一信封 {success, code, msg, data}。 */
@Schema(description = "执行器自助接口统一信封 {success, code, msg, data}。")
public record ExecutorEnvelopeVo(
        @Schema(description = "是否成功")
        boolean success,
        @Schema(description = "状态码")
        int code,
        @Schema(description = "消息")
        String msg,
        @Schema(description = "数据")
        Object data
) {
}
