package com.wenqu.ai.vo.notify;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/**
 * 通知列表行（实体全字段 + 可处理标记）。
 * <p>{@code actionable} 由列表装配时按底层记录是否仍待裁决补出（非待处理类通知不带该键）。
 */
@Schema(description = "站内通知行")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record NotificationRowVo(
        @Schema(description = "通知 ID") String id,
        @Schema(description = "归属用户 uid") String uid,
        @Schema(description = "通知类型（tool_approval / tool_ask / plan_approval / workflow_approval / "
                + "tenant_request / chat_turn_failed / tenant_approved 等）") String type,
        @Schema(description = "标题") String title,
        @Schema(description = "正文") String content,
        @Schema(description = "关联资源类型（深链用）") String refType,
        @Schema(description = "关联资源 ID（深链用）") String refId,
        @Schema(description = "关联子标识（如审批 ID / 运行 ID）") String refSub,
        @Schema(description = "同类合并计数（去重键命中的次数）") Integer hitCount,
        @Schema(description = "去重键（同类通知合并依据）") String dedupKey,
        @Schema(description = "已读标记：0=未读 1=已读") Integer readFlag,
        @Schema(description = "读取时刻（未读为 null）") LocalDateTime readTime,
        @Schema(description = "创建时刻") LocalDateTime createTime,
        @Schema(description = "底层记录是否仍待处理（true=深链过去还能裁决；非待处理类通知不返回该键）")
        Boolean actionable) {
}
