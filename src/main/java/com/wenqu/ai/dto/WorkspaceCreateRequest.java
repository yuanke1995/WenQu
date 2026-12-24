package com.wenqu.ai.dto;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 新建工作区请求。 */
@Data
@Schema(description = "新建工作区请求")
public class WorkspaceCreateRequest {
    @Schema(description = "工作区名称")
    private String name;
    @Schema(description = "绑定执行器 ID（空=不绑）")
    private String executorId;
    @Schema(description = "SSH 别名（空=不用 SSH）")
    private String sshAlias;
    @Schema(description = "授权根目录清单")
    private List<WorkspaceRootRequest> roots;
    @Schema(description = "从该工作区复制模板（空=空白新建）")
    private String fromWorkspaceId;
}
