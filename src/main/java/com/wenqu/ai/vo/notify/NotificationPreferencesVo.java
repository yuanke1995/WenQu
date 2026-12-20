package com.wenqu.ai.vo.notify;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 通知偏好（免打扰类型 + 邮件类型 + 邮件通道状态）。 */
@Schema(description = "通知偏好")
public record NotificationPreferencesVo(
        @Schema(description = "免打扰（不落站内通知）的类型") List<String> mutedTypes,
        @Schema(description = "额外投递到邮箱的类型") List<String> mailTypes,
        @Schema(description = "邮件通道是否已配置可用") boolean mailEnabled,
        @Schema(description = "本人通知邮箱（未配置为空串）") String email) {
}
