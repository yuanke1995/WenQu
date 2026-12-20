package com.wenqu.ai.vo.workflow;

import java.time.LocalDateTime;

/** 工作流版本历史行。 */
public record WorkflowVersionVo(
        Integer version,
        String note,
        String publishedBy,
        LocalDateTime publishedAt,
        boolean current) {
}
