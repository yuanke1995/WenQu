package com.wenqu.ai.vo.apikey;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;

/**
 * API Key 列表行（不含哈希与密文）。
 * <p>{@code expireAt/lastUsedAt} 为空时键不出现（改造前经 fastjson 序列化，null 值被丢弃）。
 */
@Schema(description = "API Key 列表行")
public record ApiKeyRowVo(
        @Schema(description = "Key ID") String id,
        @Schema(description = "用途名称") String name,
        @Schema(description = "明文前缀（用于辨认，不含本体）") String keyPrefix,
        @Schema(description = "是否已停用") boolean disabled,
        @Schema(description = "能力范围（空=默认集：除 kb.write 外全部）") List<String> scopes,
        @Schema(description = "是否允许作为 MCP 服务凭据") boolean mcpEnabled,
        @Schema(description = "是否已过期") boolean expired,
        @Schema(description = "过期时刻（长期有效时不返回该键）")
        @JsonInclude(JsonInclude.Include.NON_NULL) LocalDateTime expireAt,
        @Schema(description = "最近使用时刻（从未使用时不返回该键）")
        @JsonInclude(JsonInclude.Include.NON_NULL) LocalDateTime lastUsedAt,
        @Schema(description = "以谁的身份发问（恒为签发人）") String actAsUid,
        @Schema(description = "签发人 uid") String createdBy,
        @Schema(description = "签发时刻") LocalDateTime createTime,
        @Schema(description = "近 30 天调用次数") int usage30dCalls,
        @Schema(description = "近 30 天消耗 tokens") long usage30dTokens) {
}
