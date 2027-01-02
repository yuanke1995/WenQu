package com.wenqu.ai.vo.webhook;

import java.util.List;
import java.util.Set;
import io.swagger.v3.oas.annotations.media.Schema;

/** 外部回调事件目录 VO */
@Schema(description = "外部回调事件目录")
public record WebhookEventCatalogVo(
        @Schema(description = "可订阅事件名") List<String> events,
        @Schema(description = "可放开的来源选项") Set<String> sources
) {
}
