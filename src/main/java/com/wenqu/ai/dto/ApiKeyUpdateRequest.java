package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 编辑 API Key 名称与有效期请求。 */
@Data
@Schema(description = "更新 API Key 请求")
public class ApiKeyUpdateRequest {
    @Schema(description = "Key 名称（空=不修改）")
    private String name;
    @Schema(description = "过期时刻（空=不修改）")
    private String expireAt;
}
