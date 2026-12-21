package com.wenqu.ai.vo.workflow;

import io.swagger.v3.oas.annotations.media.Schema;

/** 自动化配置中的事件订阅项。 */
@Schema(description = "自动化配置中的事件订阅项")
public record WorkflowEventTriggerVo(
        @Schema(description = "事件类型（当前仅 kb.docIndexed=知识库文档解析完成）")
        String type,
        @Schema(description = "限定知识库 ID（空=全部库）")
        String kbId) {
}
