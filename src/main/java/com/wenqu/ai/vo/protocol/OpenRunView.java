package com.wenqu.ai.vo.protocol;

import io.swagger.v3.oas.annotations.media.Schema;

/** GET /v1/runs/{id} 与建轮响应：终态带 output，否则带 answer（协议 JSON 形状不变）。 */
@Schema(description = "开放运行协议响应视图")
public sealed interface OpenRunView permits OpenRunDetailVo, OpenRunTerminalVo {
}
