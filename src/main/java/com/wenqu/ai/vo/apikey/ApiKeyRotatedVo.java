package com.wenqu.ai.vo.apikey;

import io.swagger.v3.oas.annotations.media.Schema;

/** 轮换密钥的结果（归属/scope/有效期/名称不变）。 */
@Schema(description = "轮换密钥的结果")
public record ApiKeyRotatedVo(
        @Schema(description = "Key ID") String id,
        @Schema(description = "新的明文前缀") String keyPrefix,
        @Schema(description = "新的 Key 明文（只此一次）") String apiKey) {
}
