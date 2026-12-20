package com.wenqu.ai.vo.user;

import io.swagger.v3.oas.annotations.media.Schema;

/** 头像上传结果。 */
@Schema(description = "头像上传结果")
public record AvatarUploadVo(
        @Schema(description = "头像公开地址（/ai/images/avatar/...，不可猜 UUID）") String url) {
}
