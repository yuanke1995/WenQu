package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 工作流发布请求。 */
@Schema(description = "工作流发布请求")
@Data
public class WorkflowPublishRequest  {
    @Schema(description = "发布说明")
    private Object note;
}
