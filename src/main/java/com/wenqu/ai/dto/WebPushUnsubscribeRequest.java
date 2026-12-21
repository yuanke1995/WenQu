package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** Web Push 退订本机请求。 */
@Schema(description = "Web Push 退订请求")
@Data
public class WebPushUnsubscribeRequest  {
    @Schema(description = "要退订的浏览器推送端点")
    private Object endpoint;
}
