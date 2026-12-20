package com.wenqu.ai.vo.chat;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.Map;

/**
 * 排队中的插话条目。
 * <p>{@code attachments} 沿用上传时的附件元信息结构（{@code name/mime/size/fileId}），
 * 与消息气泡回显同一份口径，故保持动态行。
 */
@Schema(description = "排队中的插话条目")
public record SteerItemVo(
        @Schema(description = "条目 ID（立即发送/丢弃时回传）") String id,
        @Schema(description = "插话正文（超长已截断并加省略号）") String text,
        @Schema(description = "随插话发送的图片（原始 data URL 列表）") List<String> images,
        @Schema(description = "附件元信息列表（结构同消息气泡的 attachments）") List<Map<String, Object>> attachments,
        @Schema(description = "条目状态：PENDING=排队中 / SENT=已送出 / FAILED=送达失败") String status,
        @Schema(description = "已尝试送达次数") int attempts,
        @Schema(description = "最近一次失败原因（成功为空串）") String lastError,
        @Schema(description = "入队时刻（毫秒时间戳）") long createdAt) {
}
