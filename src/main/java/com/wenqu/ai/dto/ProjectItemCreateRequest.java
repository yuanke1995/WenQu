package com.wenqu.ai.dto;

import lombok.Data;

/** 新增工作区事项请求。 */
@Data
public class ProjectItemCreateRequest {
    private String title;
    private String note;
    private String sessionId;
}
