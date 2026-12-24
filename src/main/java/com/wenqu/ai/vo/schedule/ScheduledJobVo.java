package com.wenqu.ai.vo.schedule;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 定时任务行（带执行态：列表 / 详情 / 跳过下一次 / 立即执行）。
 * <p>{@code lastRun} 从未执行时值为 null 但键照出；不带执行态的写回包见 {@link ScheduledJobBriefVo}。
 */
@Schema(description = "定时任务行（含上次执行与健康度）")
public record ScheduledJobVo(
        @Schema(description = "所属工作区 ID（空串=没挂工作区）") String workspaceId,
        @Schema(description = "所属工作区名称（没挂为 null）") String workspaceName,
        @Schema(description = "任务 ID") String id,
        @Schema(description = "任务名称") String name,
        @Schema(description = "提问内容（每轮发给智能体的原话）") String prompt,
        @Schema(description = "绑定的智能体 ID（null=个人默认）") String agentId,
        @Schema(description = "绑定的智能体名（未绑定/已删为 null）") String agentName,
        @Schema(description = "cron 表达式（5 段：分 时 日 月 周）") String cron,
        @Schema(description = "时区") String timezone,
        @Schema(description = "是否开启深度思考") boolean deepThink,
        @Schema(description = "本轮指定模型引用（空=跟随会话/个人默认）") String modelRef,
        @Schema(description = "通知策略：all=全部 / failure=仅失败 / none=不通知") String notifyOn,
        @Schema(description = "失败重试次数上限") int maxRetries,
        @Schema(description = "重试间隔（秒）") int retryIntervalSec,
        @Schema(description = "单轮超时（秒；null=不限）") Integer timeoutSec,
        @Schema(description = "停止执行时刻（ISO 字符串；null=长期有效）") String endAt,
        @Schema(description = "是否启用") boolean enabled,
        @Schema(description = "本轮是否正在执行") boolean running,
        @Schema(description = "下次执行时刻（ISO 字符串；停用为 null）") String nextRunAt,
        @Schema(description = "上次执行时刻（ISO 字符串；从未执行为 null）") String lastRunAt,
        @Schema(description = "绑定的会话 ID（每轮复用同一条会话）") String sessionId,
        @Schema(description = "创建时刻（ISO 字符串）") String createTime,
        @Schema(description = "上次执行明细（从未执行为 null）") ScheduledRunVo lastRun,
        @Schema(description = "近 7 天健康度") ScheduledJobHealthVo health) {

    /** 去掉执行态（{@code lastRun/health}）的写回包形状。 */
    public ScheduledJobBriefVo brief() {
        return new ScheduledJobBriefVo(workspaceId, workspaceName, id, name, prompt, agentId, agentName,
                cron, timezone, deepThink, modelRef, notifyOn, maxRetries, retryIntervalSec, timeoutSec,
                endAt, enabled, running, nextRunAt, lastRunAt, sessionId, createTime);
    }
}
