package com.wenqu.ai.vo.workflow;

import com.wenqu.ai.model.Workflow;

import java.time.LocalDateTime;

/**
 * 工作流定义视图（列表行与详情共用）。
 * <p>字段与 {@link Workflow} 对外序列化保持一致：派生字段（lastRun* / myPermission / mine /
 * callbackSecretSet）照旧带上；回调密钥在查询层已被置空。
 */
public record WorkflowVo(
        String id,
        String uid,
        String name,
        String description,
        String dsl,
        String status,
        String publishedDsl,
        Integer publishedVersion,
        LocalDateTime publishedAt,
        String publishedBy,
        String scheduleCron,
        String scheduleTimezone,
        Integer scheduleEnabled,
        LocalDateTime scheduleNextRunAt,
        String callbackUrl,
        String callbackSecret,
        Integer webhookEnabled,
        String webhookToken,
        String eventTriggers,
        String lastRunStatus,
        LocalDateTime lastRunAt,
        String lastRunId,
        String myPermission,
        Boolean mine,
        Boolean callbackSecretSet,
        LocalDateTime createTime,
        LocalDateTime updateTime,
        String projectId) {

    /** 从实体映射为响应视图。 */
    public static WorkflowVo from(Workflow w) {
        if (w == null) return null;
        return new WorkflowVo(
                w.getId(),
                w.getUid(),
                w.getName(),
                w.getDescription(),
                w.getDsl(),
                w.getStatus(),
                w.getPublishedDsl(),
                w.getPublishedVersion(),
                w.getPublishedAt(),
                w.getPublishedBy(),
                w.getScheduleCron(),
                w.getScheduleTimezone(),
                w.getScheduleEnabled(),
                w.getScheduleNextRunAt(),
                w.getCallbackUrl(),
                w.getCallbackSecret(),
                w.getWebhookEnabled(),
                w.getWebhookToken(),
                w.getEventTriggers(),
                w.getLastRunStatus(),
                w.getLastRunAt(),
                w.getLastRunId(),
                w.getMyPermission(),
                w.getMine(),
                w.getCallbackSecretSet(),
                w.getCreateTime(),
                w.getUpdateTime(),
                w.getProjectId());
    }
}
