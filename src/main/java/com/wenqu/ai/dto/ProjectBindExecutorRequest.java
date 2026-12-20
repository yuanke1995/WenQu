package com.wenqu.ai.dto;

import lombok.Data;

import java.util.List;

/** 绑定本机执行器目录请求。 */
@Data
public class ProjectBindExecutorRequest {
    private String executorId;
    private List<ProjectRootRequest> roots;
}
