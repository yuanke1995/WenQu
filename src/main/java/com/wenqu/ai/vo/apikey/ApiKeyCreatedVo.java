package com.wenqu.ai.vo.apikey;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 新建 API Key 的返回（明文只此一次）。 */
@Schema(description = "新建 API Key 的返回（明文只此一次）")
public record ApiKeyCreatedVo(
        @Schema(description = "Key ID") String id,
        @Schema(description = "用途名称") String name,
        @Schema(description = "明文前缀") String keyPrefix,
        @Schema(description = "以谁的身份发问（恒为签发人）") String actAsUid,
        @Schema(description = "能力范围") List<String> scopes,
        @Schema(description = "Key 明文（关闭后需从列表「眼睛」回显）") String apiKey) {
}
