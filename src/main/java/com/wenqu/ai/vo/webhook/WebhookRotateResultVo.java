package com.wenqu.ai.vo.webhook;

import java.time.LocalDateTime;
import io.swagger.v3.oas.annotations.media.Schema;

/** 密钥轮换结果 VO（新明文仅此一次返回） */
@Schema(description = "外部回调密钥轮换结果")
public record WebhookRotateResultVo(
        @Schema(description = "新签名密钥明文（只显示一次，请妥善保存）") String secret,
        @Schema(description = "旧密钥双签失效时刻") LocalDateTime prevExpireAt
) {
}
