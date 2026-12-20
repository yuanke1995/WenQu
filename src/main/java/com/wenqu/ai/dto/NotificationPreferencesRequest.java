package com.wenqu.ai.dto;
import lombok.Data;
/** 通知类型偏好保存请求。 */
@Data
public class NotificationPreferencesRequest {
    private Object mutedTypes;
    private Object mailTypes;
}
