package com.wenqu.ai.vo.workflow;

import java.time.LocalDateTime;
import com.wenqu.ai.model.Workflow;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 工作流定义视图（列表行与详情共用）。
 * <p>字段与 {@link Workflow} 对外序列化保持一致：派生字段（lastRun* / myPermission / mine /
 * callbackSecretSet）照旧带上；回调密钥在查询层已被置空。
 */
@Schema(description = "工作流定义视图（列表行与详情共用）")
public record WorkflowVo(
        @Schema(description = "工作流 ID")
        String id,
        @Schema(description = "创建者 uid（谁建归谁）")
        String uid,
        @Schema(description = "名称")
        String name,
        @Schema(description = "描述")
        String description,
        @Schema(description = "当前草稿 DSL（JSON 全文，画布加载即还原图形）")
        String dsl,
        @Schema(description = "状态：draft=草稿 published=已发布")
        String status,
        @Schema(description = "已发布版本锁定的 DSL（未发布为 null）")
        String publishedDsl,
        @Schema(description = "当前发布版本号（未发布为 null）")
        Integer publishedVersion,
        @Schema(description = "发布时间（未发布为 null）")
        LocalDateTime publishedAt,
        @Schema(description = "发布人 uid")
        String publishedBy,
        @Schema(description = "定时规则（5 段 cron；null=未配置）")
        String scheduleCron,
        @Schema(description = "定时规则的解释时区")
        String scheduleTimezone,
        @Schema(description = "是否启用定时触发")
        Integer scheduleEnabled,
        @Schema(description = "下次定时执行时刻")
        LocalDateTime scheduleNextRunAt,
        @Schema(description = "轮终回调地址（null=不回调）")
        String callbackUrl,
        @Schema(description = "回调签名密钥（查询层已置空，永不出服务端）")
        String callbackSecret,
        @Schema(description = "是否启用 webhook 入站触发")
        Integer webhookEnabled,
        @Schema(description = "webhook 令牌明文")
        String webhookToken,
        @Schema(description = "事件订阅 JSON（null=未订阅）")
        String eventTriggers,
        @Schema(description = "最近一次运行状态（派生字段，不落库）")
        String lastRunStatus,
        @Schema(description = "最近一次运行时刻（派生字段）")
        LocalDateTime lastRunAt,
        @Schema(description = "最近一次运行 ID（派生字段）")
        String lastRunId,
        @Schema(description = "当前用户对该工作流的有效权限：MANAGE/READ")
        String myPermission,
        @Schema(description = "是否为当前用户创建")
        Boolean mine,
        @Schema(description = "是否已配置回调签名密钥")
        Boolean callbackSecretSet,
        @Schema(description = "创建时间")
        LocalDateTime createTime,
        @Schema(description = "更新时间")
        LocalDateTime updateTime,
        @Schema(description = "归属工作区 ID（未挂工作区为 null）")
        String workspaceId) {

    /** 从实体映射为响应视图。 */
    public static WorkflowVo from(Workflow w) {
        if (w == null){ return null; }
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
                w.getWorkspaceId());
    }
}
