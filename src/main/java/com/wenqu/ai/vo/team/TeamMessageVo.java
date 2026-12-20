package com.wenqu.ai.vo.team;

import io.swagger.v3.oas.annotations.media.Schema;

/** 团队邮箱消息（跨成员聚合）。 */
@Schema(description = "团队邮箱消息（跨成员聚合，按框架返回顺序）")
public record TeamMessageVo(
        @Schema(description = "消息序号（框架自增，越大越新）") long id,
        @Schema(description = "发送方（成员名；lead 表示主成员）") String from,
        @Schema(description = "接收方（成员名）") String to,
        @Schema(description = "消息正文") String text,
        @Schema(description = "发送时间（框架未提供该字段，恒为空串）") String at) {
}
