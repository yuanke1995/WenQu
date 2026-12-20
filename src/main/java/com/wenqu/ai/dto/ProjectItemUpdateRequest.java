package com.wenqu.ai.dto;

import lombok.Data;

/** 更新工作区事项请求（传才改）。 */
@Data
public class ProjectItemUpdateRequest {
    private String title;
    private String note;
    private String status;
    private String sessionId;
}
