package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

/** 成员分页/导出共用查询条件（@ModelAttribute 绑定 query 参数）。 */
@Data
@Schema(description = "成员分页/导出共用查询条件（@ModelAttribute 绑定 query 参数）")
public class UserPageQuery {
    @Schema(description = "关键词（匹配账号/昵称/邮箱）")
    private String kw;
    @Schema(description = "部门 ID")
    private String departmentId;
    @Schema(description = "状态：1=启用 0=禁用")
    private Integer status;
    @Schema(description = "只看被锁定的账号")
    private Boolean locked;
    @Schema(description = "最小连续失败次数")
    private Integer minFail;
    @Schema(description = "超过 N 天未登录")
    private Integer inactiveDays;
    @Schema(description = "只看今日登录过的")
    private Boolean loggedInToday;
    @Schema(description = "认证来源筛选")
    private String authSource;
    @Schema(description = "角色来源筛选")
    private String roleSource;
    @Schema(description = "只看未分配部门的")
    private Boolean unassigned;
    @Schema(description = "页码（从 1 起，省略=1）")
    private Integer page = 1;
    @Schema(description = "每页条数（省略=20）")
    private Integer size = 20;
}
