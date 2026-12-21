package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import java.util.List;

/** 批量操作成员请求。 */
@Data
@Schema(description = "成员批量操作请求")
public class UserBatchRequest {
    @Schema(description = "批量动作：delete/enable/disable/assign-role/assign-dept 等")
    private String action;
    @Schema(description = "成员账号清单")
    private List<Object> uids;
    @Schema(description = "角色码清单（action=assign-role 时用）")
    private List<Object> roles;
    @Schema(description = "部门 ID（action=assign-dept 时用）")
    private String departmentId;
    @Schema(description = "状态（action=enable/disable 时用）")
    private Object status;
    @Schema(description = "是否仅处理当前未设置的账号")
    private Object onlyIfBlank;
}
