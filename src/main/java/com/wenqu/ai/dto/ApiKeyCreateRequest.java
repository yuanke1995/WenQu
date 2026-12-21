package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 签发 API Key 请求。 */
@Data
@Schema(description = "创建 API Key 请求")
public class ApiKeyCreateRequest {
    @Schema(description = "Key 名称（便于区分用途）")
    private Object name;
    @Schema(description = "过期时刻（yyyy-MM-dd HH:mm:ss；空=永不过期）")
    private Object expireAt;
    @Schema(description = "授权范围码清单（如 chat/kb.read/runs.write）")
    private Object scopes;
}
