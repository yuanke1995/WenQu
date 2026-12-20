package com.wenqu.ai.vo.workflow;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;
import java.util.List;

/** 工作流自动化配置（定时 / 回调 / webhook / 事件订阅；回调密钥只回是否已设）。 */
@Schema(description = "工作流自动化配置（定时 / 回调 / webhook / 事件订阅）")
public record WorkflowAutomationVo(
        @Schema(description = "工作流 ID")
        String id,
        @Schema(description = "是否启用定时触发")
        boolean scheduleEnabled,
        @Schema(description = "定时规则（5 段：分 时 日 月 周；未配置为 null）")
        String cron,
        @Schema(description = "定时规则的解释时区（null=Asia/Shanghai）")
        String timezone,
        @Schema(description = "下次执行时刻（未启用为 null）")
        LocalDateTime nextRunAt,
        @Schema(description = "轮终回调地址（null=不回调）")
        String callbackUrl,
        @Schema(description = "是否已配置回调签名密钥（密钥本体不外泄）")
        boolean callbackSecretSet,
        @Schema(description = "是否启用 webhook 入站触发")
        boolean webhookEnabled,
        @Schema(description = "webhook 令牌明文（管理权已把关，外部系统配置时复制）")
        String webhookToken,
        @Schema(description = "webhook 完整路径（未生成令牌为 null）")
        String webhookPath,
        @Schema(description = "工作流是否已发布（未发布时 webhook 触发会被跳过）")
        boolean webhookPublished,
        @Schema(description = "事件订阅清单")
        List<WorkflowEventTriggerVo> eventTriggers,
        @Schema(description = "工作流是否已发布")
        boolean published) {
}
