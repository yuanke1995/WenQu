package com.wenqu.ai.vo.workflow;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;

/** 工作流节点「留空」时展示的内置默认值。 */
@Schema(description = "工作流节点「留空」时展示的内置默认值")
public record WorkflowConfigDefaultsVo(
        @JsonProperty("retrieval.minContextScore")
        @Schema(description = "检索节点低分门的内置默认值（节点留空时实际按命中块所属知识库的库级参数生效，此处仅供画布展示）")
        double retrievalMinContextScore) {
}
