package com.wenqu.ai.vo.protocol;

import java.util.List;
import com.fasterxml.jackson.annotation.JsonInclude;

/** 开放运行审批提交结果。 */
public record OpenRunApprovalVo(
        String runId,
        String approvalId,
        String kind,
        String decision,
        boolean accepted,
        @JsonInclude(JsonInclude.Include.NON_NULL) List<String> autoResolved) {
}
