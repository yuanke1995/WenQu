package com.wenqu.ai.vo.workflow;

import com.fasterxml.jackson.annotation.JsonProperty;

/** 工作流节点「留空」时展示的内置默认值。 */
public record WorkflowConfigDefaultsVo(
        @JsonProperty("retrieval.minContextScore") double retrievalMinContextScore) {
}
