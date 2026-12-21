package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 通用连通性探测请求。 */
@Schema(description = "配置连通性探测请求")
@Data
public class ConfigProbeRequest  {
    @Schema(description = "探测类型：chat/vision/embedding/rerank/audio/keyword/ocrmineru/ocrpp/sandbox/websearch")
    private String group;
    @Schema(description = "服务地址")
    private String baseUrl;
    @Schema(description = "密钥（可传掩码复用已存值）")
    private String apiKey;
    @Schema(description = "模型 ID")
    private String model;
    @Schema(description = "路径覆盖")
    private String path;
}
