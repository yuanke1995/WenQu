package com.wenqu.ai.dto;

import lombok.Data;

/** 工作区归档/恢复请求：status=active|archived。 */
@Data
public class ProjectStatusRequest {
    private String status;
}
