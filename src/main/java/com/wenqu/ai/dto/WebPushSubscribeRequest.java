package com.wenqu.ai.dto;
import lombok.Data;
/** Web Push 订阅本机请求。 */
@Data
public class WebPushSubscribeRequest {
    private Object endpoint;
    private Object keys;
}
