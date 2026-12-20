package com.wenqu.ai.dto;

import lombok.Data;

/** 成员分页/导出共用查询条件（@ModelAttribute 绑定 query 参数）。 */
@Data
public class UserPageQuery {
    private String kw;
    private String departmentId;
    private Integer status;
    private Boolean locked;
    private Integer minFail;
    private Integer inactiveDays;
    private Boolean loggedInToday;
    private String authSource;
    private String roleSource;
    private Boolean unassigned;
    private Integer page = 1;
    private Integer size = 20;
}
