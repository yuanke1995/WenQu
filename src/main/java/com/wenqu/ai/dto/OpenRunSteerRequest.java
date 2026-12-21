package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 开放运行插话请求。 */
@Schema(description = "开放 API 运行插话请求")
@Data
public class OpenRunSteerRequest  {
    @Schema(description = "插话内容")
    private Object text;
}
