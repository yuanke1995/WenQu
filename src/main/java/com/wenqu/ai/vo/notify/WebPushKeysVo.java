package com.wenqu.ai.vo.notify;

import io.swagger.v3.oas.annotations.media.Schema;

/** 新生成的 VAPID 密钥对（只回显，不落库）。 */
@Schema(description = "新生成的 VAPID 密钥对（只回显，不落库）")
public record WebPushKeysVo(
        @Schema(description = "X509 公钥（贴到 AI_VAPID_PUBLIC_KEY）") String publicKey,
        @Schema(description = "PKCS8 私钥（贴到 AI_VAPID_PRIVATE_KEY）") String privateKey,
        @Schema(description = "VAPID subject（mailto: 或站点地址）") String subject,
        @Schema(description = "配置提示（环境变量名与编码口径）") String envHint) {
}
