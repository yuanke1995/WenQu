package com.wenqu.ai.vo.audit;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.Map;

/**
 * 审计事件分页结果。
 * <p>行结构由查询 SQL 的列决定（id/ts/level/action/actor_uid/... ），保持动态行。
 */
@Schema(description = "审计事件分页结果")
public record AuditPageVo(
        @Schema(description = "符合筛选条件的总数") long total,
        @Schema(description = "本页事件（列见 c_ai_audit_event）") List<Map<String, Object>> items,
        @Schema(description = "当前页码（1 起）") int page,
        @Schema(description = "每页条数") int size,
        @Schema(description = "可选的动作名全集（筛选下拉数据源）") List<String> actions,
        @Schema(description = "启动以来因队列满丢弃的事件数") long droppedSinceStart) {
}
