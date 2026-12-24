package com.wenqu.ai.dto;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 绑定本机执行器目录请求。 */
@Data
@Schema(description = "工作区绑定本机执行器请求")
public class WorkspaceBindExecutorRequest {
    @Schema(description = "执行器 ID")
    private String executorId;
    @Schema(description = "授权根目录清单 [{path,alias}]")
    private List<WorkspaceRootRequest> roots;
}
