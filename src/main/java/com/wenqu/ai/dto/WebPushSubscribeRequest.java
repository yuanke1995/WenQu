package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** Web Push 订阅本机请求。 */
@Data
@Schema(description = "Web Push 订阅请求")
public class WebPushSubscribeRequest {
    @Schema(description = "浏览器推送端点")
    private Object endpoint;
    @Schema(description = "订阅密钥 {p256dh,auth}")
    private Object keys;
}
