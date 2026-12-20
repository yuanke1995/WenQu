package com.wenqu.ai.vo.session;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 手动压缩上下文结果。
 * <p>{@code scheduled=true}（没压成、排到下一次提问前）时只回 {@code scheduled/compressedTurns} 两键，
 * 其余三键不出现——与改造前逐键一致，故按非空下发。
 */
@Schema(description = "手动压缩上下文结果")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SessionCompactVo(
        @Schema(description = "是否只是排到了下一次提问前（true=本次没压成）") boolean scheduled,
        @Schema(description = "被折进摘要的消息条数（scheduled=true 时为 0）") int compressedTurns,
        @Schema(description = "释放的上下文 tokens（scheduled=true 时不返回）") Integer freedTokens,
        @Schema(description = "压缩后的摘要正文（scheduled=true 时不返回）") String summary,
        @Schema(description = "摘要正文占用的 tokens 估算（scheduled=true 时不返回）") Integer summaryTokens) {
}
