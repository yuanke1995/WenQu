package com.wenqu.ai.vo.share;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 会话只读分享页（{@code /share/session/{token}}）。
 * <p>{@code messages} 是分享用的精简消息行（role/content/time/images/sources/artifacts），
 * 字段随历史行的可选内容增减，故保持动态行。
 */
@Schema(description = "会话只读分享页内容")
public record ShareSessionPageVo(
        @Schema(description = "会话标题（已删除会话为空串）") String title,
        @Schema(description = "开始分享的时刻") LocalDateTime sharedAt,
        @Schema(description = "只读消息（已剔除工具过程/思考/用量等内部信息）") List<Map<String, Object>> messages) {
}
