package com.wenqu.ai.vo.quota;

import io.swagger.v3.oas.annotations.media.Schema;

/** 配额总览里的单个主体用量。 */
@Schema(description = "配额总览里的单个主体用量")
public record QuotaSubjectUsageVo(
        @Schema(description = "主体类型：user / api_key / share / system")
        String subjectType,
        @Schema(description = "主体 ID（API Key ID / 用户 uid / 分享 ID）")
        String subjectId,
        @Schema(description = "主体展示名（API Key 用途名称 / 用户名 / 分享对应的智能体名；解析不到为 null，前端回退显示 ID）")
        String subjectName,
        @Schema(description = "主体可辨认前缀（API Key 的 keyPrefix；其它类型为 null）")
        String subjectPrefix,
        @Schema(description = "当前活跃并发 Run")
        int concurrencyUsed,
        @Schema(description = "并发上限；0=不限")
        int concurrencyLimit,
        @Schema(description = "并发上限来源：platform / tenant / subject")
        String concurrencySource,
        @Schema(description = "当前挂起 Run")
        int suspendedUsed,
        @Schema(description = "挂起上限；0=不限")
        int suspendedLimit,
        @Schema(description = "挂起上限来源")
        String suspendedSource,
        @Schema(description = "当前 rate.chat 已用")
        int rateChatUsed,
        @Schema(description = "rate.chat 上限；0=不限")
        int rateChatLimit,
        @Schema(description = "rate.chat 窗口秒数")
        Integer rateChatWindowSeconds,
        @Schema(description = "rate.chat 上限来源：platform / tenant / subject")
        String rateChatSource,
        @Schema(description = "近 30 天调用次数（API Key 取开放 API 调用台账；其它主体暂无口径记 0）")
        long usage30dCalls
) {
}
