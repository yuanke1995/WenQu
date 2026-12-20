package com.wenqu.ai.vo.workflow;

import java.time.LocalDateTime;
import java.util.List;

/** 工作流自动化配置（定时 / 回调 / webhook / 事件订阅；回调密钥只回是否已设）。 */
public record WorkflowAutomationVo(
        String id,
        boolean scheduleEnabled,
        String cron,
        String timezone,
        LocalDateTime nextRunAt,
        String callbackUrl,
        boolean callbackSecretSet,
        boolean webhookEnabled,
        String webhookToken,
        String webhookPath,
        boolean webhookPublished,
        List<WorkflowEventTriggerVo> eventTriggers,
        boolean published) {
}
