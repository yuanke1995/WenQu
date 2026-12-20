package com.wenqu.ai.dto;

import lombok.Data;

import java.util.List;

/** 新建工作区请求。 */
@Data
public class ProjectCreateRequest {
    private String name;
    private String executorId;
    private String sshAlias;
    private List<ProjectRootRequest> roots;
    private String fromProjectId;
}
