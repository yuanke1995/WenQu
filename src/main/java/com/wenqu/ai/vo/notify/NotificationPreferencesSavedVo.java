package com.wenqu.ai.vo.notify;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 保存通知偏好后的回显（只回两类清单）。 */
@Schema(description = "保存通知偏好后的回显")
public record NotificationPreferencesSavedVo(
        @Schema(description = "免打扰类型") List<String> mutedTypes,
        @Schema(description = "邮件类型") List<String> mailTypes) {
}
