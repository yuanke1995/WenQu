package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 通知类型偏好保存请求。 */
@Data
@Schema(description = "通知偏好请求")
public class NotificationPreferencesRequest {
    @Schema(description = "静音的通知类型清单")
    private Object mutedTypes;
    @Schema(description = "开启邮件提醒的通知类型清单")
    private Object mailTypes;
}
