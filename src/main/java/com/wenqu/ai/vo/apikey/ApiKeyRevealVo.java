package com.wenqu.ai.vo.apikey;

import io.swagger.v3.oas.annotations.media.Schema;

/** Key 明文回显。 */
@Schema(description = "Key 明文回显")
public record ApiKeyRevealVo(
        @Schema(description = "Key 明文") String apiKey) {
}
